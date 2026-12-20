import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;
import 'dart:typed_data';

import 'torch_checkpoint.dart';

/// Bộ ghi protobuf tối giản, đủ cho định dạng ONNX.
class _Proto {
  final BytesBuilder _out = BytesBuilder(copy: false);

  void _varint(int v) {
    while (v > 127 || v < 0) {
      _out.addByte((v & 127) | 128);
      v = v >>> 7;
    }
    _out.addByte(v);
  }

  void integer(int field, int v) {
    _varint(field << 3);
    _varint(v);
  }

  void float(int field, double v) {
    _varint(field << 3 | 5);
    _out.add((ByteData(4)..setFloat32(0, v, Endian.little)).buffer.asUint8List());
  }

  void bytes(int field, List<int> v) {
    _varint(field << 3 | 2);
    _varint(v.length);
    _out.add(v);
  }

  void string(int field, String v) => bytes(field, utf8.encode(v));
  void message(int field, _Proto v) => bytes(field, v.done());
  Uint8List done() => _out.toBytes();
}

const _float = 1, _int8 = 3, _int64 = 7;

/// Dựng đồ thị ONNX từng nút một. Mỗi hàm trả về tên tensor đầu ra.
class OnnxGraph {
  OnnxGraph(this.name);

  final String name;
  final List<_Proto> _nodes = [], _inits = [], _inputs = [], _outputs = [];
  int _next = 0;

  String _fresh(String hint) => '${hint}_${_next++}';

  _Proto _valueInfo(String name, List<Object> dims) {
    final shape = _Proto();
    for (final d in dims) {
      shape.message(1, d is int ? (_Proto()..integer(1, d)) : (_Proto()..string(2, '$d')));
    }
    final tensor = _Proto()
      ..integer(1, _float)
      ..message(2, shape);
    return _Proto()
      ..string(1, name)
      ..message(2, _Proto()..message(1, tensor));
  }

  String input(String name, List<Object> dims) {
    _inputs.add(_valueInfo(name, dims));
    return name;
  }

  void output(String from, String name, List<Object> dims) {
    node('Identity', [from], outputs: [name]);
    _outputs.add(_valueInfo(name, dims));
  }

  String _init(String hint, int type, List<int> dims, TypedData data) {
    final id = _fresh(hint);
    final t = _Proto();
    for (final d in dims) {
      t.integer(1, d);
    }
    t
      ..integer(2, type)
      ..string(8, id)
      ..bytes(9, data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes));
    _inits.add(t);
    return id;
  }

  String floats(List<int> dims, List<double> v) =>
      _init('w', _float, dims, v is Float32List ? v : Float32List.fromList(v));
  String int8s(List<int> dims, Int8List v) => _init('q', _int8, dims, v);
  String ints(List<int> v) => _init('i', _int64, [v.length], Int64List.fromList(v));
  String scalarInt(int v) => _init('i', _int64, [], Int64List.fromList([v]));
  String scalar(double v) => floats([], [v]);

  List<String> node(
    String op,
    List<String> inputs, {
    int outs = 1,
    List<String>? outputs,
    Map<String, Object> attrs = const {},
    String domain = '',
  }) {
    final result = outputs ?? [for (var i = 0; i < outs; i++) _fresh(op.toLowerCase())];
    final n = _Proto();
    for (final i in inputs) {
      n.string(1, i);
    }
    for (final o in result) {
      n.string(2, o);
    }
    n
      ..string(3, _fresh(op))
      ..string(4, op);
    attrs.forEach((key, v) {
      final a = _Proto()..string(1, key);
      switch (v) {
        case int():
          a
            ..integer(3, v)
            ..integer(20, 2);
        case double():
          a
            ..float(2, v)
            ..integer(20, 1);
        case String():
          a
            ..string(4, v)
            ..integer(20, 3);
        case List<int>():
          for (final e in v) {
            a.integer(8, e);
          }
          a.integer(20, 7);
        default:
          throw ArgumentError('Thuộc tính $key có kiểu lạ');
      }
      n.message(5, a);
    });
    if (domain.isNotEmpty) n.string(7, domain);
    _nodes.add(n);
    return result;
  }

  String op(String type, List<String> inputs, [Map<String, Object> attrs = const {}]) =>
      node(type, inputs, attrs: attrs).first;

  String add(String a, String b) => op('Add', [a, b]);
  String mul(String a, String b) => op('Mul', [a, b]);
  String transpose(String x, List<int> perm) => op('Transpose', [x], {'perm': perm});
  String reshape(String x, List<int> shape) => op('Reshape', [x, ints(shape)]);
  String concat(List<String> xs, int axis) => op('Concat', xs, {'axis': axis});
  String slice(String x, int axis, int start, int end) =>
      op('Slice', [x, ints([start]), ints([end]), ints([axis])]);

  /// `nn.Linear` trên trục cuối. [weight] có dạng (ra, vào) như PyTorch.
  String linear(String x, Tensor weight, Tensor bias) {
    final rows = weight.shape[0], cols = weight.shape[1];
    final t = Float32List(rows * cols);
    for (var r = 0; r < rows; r++) {
      for (var c = 0; c < cols; c++) {
        t[c * rows + r] = weight.data[r * cols + c];
      }
    }
    return add(op('MatMul', [x, floats([cols, rows], t)]), floats([rows], bias.data));
  }

  /// `nn.LSTM` một lớp với đầu vào (chuỗi, lô, đặc trưng).
  ///
  /// [weights] là [ih, hh, bias_ih, bias_hh] cho từng chiều.
  /// Trả về [Y, Y_h, Y_c]; Y có dạng (chuỗi, chiều, lô, ẩn).
  List<String> lstm(
    String x,
    List<List<Tensor>> weights, {
    String h0 = '',
    String c0 = '',
    required bool quantize,
  }) {
    final dirs = weights.length;
    final hidden = weights[0][1].shape[1], inputs = weights[0][0].shape[1];

    // PyTorch xếp cổng theo i,f,c,o còn ONNX theo i,o,f,c.
    const order = [0, 3, 1, 2];
    Float32List gates(Tensor t, int cols) {
      final block = hidden * cols;
      final out = Float32List(block * 4);
      for (var g = 0; g < 4; g++) {
        out.setRange(g * block, (g + 1) * block, t.data, order[g] * block);
      }
      return out;
    }

    Float32List join(int which, int cols) =>
        Float32List.fromList([for (final d in weights) ...gates(d[which], cols)]);

    final w = join(0, inputs), r = join(1, hidden);
    final b = Float32List.fromList([
      for (final d in weights) ...[...gates(d[2], 1), ...gates(d[3], 1)],
    ]);
    final bias = floats([dirs, 8 * hidden], b);
    final attrs = {
      'hidden_size': hidden,
      'direction': dirs == 2 ? 'bidirectional' : 'forward',
    };
    if (!quantize) {
      return node(
        'LSTM',
        [
          x,
          floats([dirs, 4 * hidden, inputs], w),
          floats([dirs, 4 * hidden, hidden], r),
          bias,
          '',
          h0,
          c0,
        ],
        outs: 3,
        attrs: attrs,
      );
    }
    final qw = _quantizeLstm(w, dirs, 4 * hidden, inputs);
    final qr = _quantizeLstm(r, dirs, 4 * hidden, hidden);
    return node(
      'DynamicQuantizeLSTM',
      [x, qw[0], qr[0], bias, '', h0, c0, '', qw[1], qw[2], qr[1], qr[2]],
      outs: 3,
      attrs: attrs,
      domain: 'com.microsoft',
    );
  }

  /// Lượng tử hóa int8 đối xứng theo từng cổng ẩn, chuyển vị về (chiều, vào, 4H).
  List<String> _quantizeLstm(Float32List w, int dirs, int rows, int cols) {
    final q = Int8List(w.length);
    final scales = Float32List(dirs * rows);
    for (var d = 0; d < dirs; d++) {
      for (var r = 0; r < rows; r++) {
        final base = (d * rows + r) * cols;
        var peak = 0.0;
        for (var c = 0; c < cols; c++) {
          peak = math.max(peak, w[base + c].abs());
        }
        final scale = peak == 0 ? 1.0 : peak / 127;
        scales[d * rows + r] = scale;
        for (var c = 0; c < cols; c++) {
          q[(d * cols + c) * rows + r] = (w[base + c] / scale).round().clamp(-127, 127);
        }
      }
    }
    return [
      int8s([dirs, cols, rows], q),
      floats([dirs, rows], scales),
      int8s([dirs, rows], Int8List(dirs * rows)),
    ];
  }

  void save(String path) {
    final g = _Proto();
    for (final n in _nodes) {
      g.message(1, n);
    }
    g.string(2, name);
    for (final t in _inits) {
      g.message(5, t);
    }
    for (final i in _inputs) {
      g.message(11, i);
    }
    for (final o in _outputs) {
      g.message(12, o);
    }
    final model = _Proto()
      ..integer(1, 8)
      ..string(2, 'project_1 model_export')
      ..message(7, g)
      ..message(8, _Proto()..string(1, '')..integer(2, 17))
      ..message(8, _Proto()..string(1, 'com.microsoft')..integer(2, 1));
    File(path)
      ..parent.createSync(recursive: true)
      ..writeAsBytesSync(model.done());
    stdout.writeln('$path: ${(File(path).lengthSync() / 1e6).toStringAsFixed(1)} MB');
  }
}
