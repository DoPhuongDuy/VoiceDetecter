import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

/// Một tensor float32 đọc từ checkpoint, luôn nằm liền mạch theo hàng.
class Tensor {
  Tensor(this.shape, this.data);

  final List<int> shape;
  final Float32List data;
}

class _Global {
  _Global(this.name);
  final String name;
}

class _Storage {
  _Storage(this.type, this.key);
  final String type;
  final String key;
}

class _TensorRef {
  _TensorRef(this.storage, this.offset, this.shape, this.strides);
  final _Storage storage;
  final int offset;
  final List<int> shape;
  final List<int> strides;
}

class _Mark {
  const _Mark();
}

/// Đọc checkpoint PyTorch (định dạng zip) đã được giải nén ra thư mục.
///
/// Chỉ hiểu đúng các lệnh pickle mà `torch.save` sinh ra, và không bao giờ
/// thực thi hàm nào trong file, nên an toàn hơn `pickle.load`.
class TorchCheckpoint {
  TorchCheckpoint._(this._dir, this._tensors);

  final Directory _dir;
  final Map<String, _TensorRef> _tensors;

  Iterable<String> get keys => _tensors.keys;

  static TorchCheckpoint open(String dir) {
    final bytes = File('$dir/data.pkl').readAsBytesSync();
    final root = _Unpickler(bytes).load();
    final out = <String, _TensorRef>{};
    _collect(root, '', out);
    return TorchCheckpoint._(Directory(dir), out);
  }

  static void _collect(Object? node, String path, Map<String, _TensorRef> out) {
    if (node is _TensorRef) {
      out[path] = node;
    } else if (node is Map) {
      node.forEach((k, v) => _collect(v, path.isEmpty ? '$k' : '$path/$k', out));
    } else if (node is List) {
      for (var i = 0; i < node.length; i++) {
        _collect(node[i], path.isEmpty ? '$i' : '$path/$i', out);
      }
    }
  }

  List<int> shapeOf(String key) => _ref(key).shape;

  _TensorRef _ref(String key) =>
      _tensors[key] ?? (throw StateError('Thiếu tensor "$key" trong checkpoint'));

  Tensor read(String key) {
    final ref = _ref(key);
    if (ref.storage.type != 'torch FloatStorage') {
      throw StateError('"$key" có kiểu ${ref.storage.type}, cần FloatStorage');
    }
    final raw = File('${_dir.path}/data/${ref.storage.key}').readAsBytesSync();
    final all = raw.buffer.asFloat32List(raw.offsetInBytes, raw.length ~/ 4);
    final count = ref.shape.fold(1, (a, b) => a * b);
    final data = Float32List(count);
    final index = List.filled(ref.shape.length, 0);
    for (var n = 0; n < count; n++) {
      var at = ref.offset;
      for (var d = 0; d < index.length; d++) {
        at += index[d] * ref.strides[d];
      }
      data[n] = all[at];
      for (var d = index.length - 1; d >= 0; d--) {
        if (++index[d] < ref.shape[d]) break;
        index[d] = 0;
      }
    }
    return Tensor(ref.shape, data);
  }
}

class _Unpickler {
  _Unpickler(this._b) : _view = ByteData.sublistView(_b);

  final Uint8List _b;
  final ByteData _view;
  final List<Object?> _stack = [];
  final Map<int, Object?> _memo = {};
  int _p = 0;

  int _u8() => _b[_p++];
  int _u16() => _view.getUint16((_p += 2) - 2, Endian.little);
  int _i32() => _view.getInt32((_p += 4) - 4, Endian.little);

  String _utf8(int n) => utf8.decode(Uint8List.sublistView(_b, (_p += n) - n, _p));

  String _line() {
    final start = _p;
    while (_b[_p] != 10) {
      _p++;
    }
    return utf8.decode(Uint8List.sublistView(_b, start, _p++));
  }

  List<Object?> _popMark() {
    final at = _stack.lastIndexWhere((e) => e is _Mark);
    final items = _stack.sublist(at + 1);
    _stack.length = at;
    return items;
  }

  void _setItems(Map<Object?, Object?> map, List<Object?> kv) {
    for (var i = 0; i < kv.length; i += 2) {
      map[kv[i]] = kv[i + 1];
    }
  }

  Object? _reduce(Object? fn, List<Object?> args) {
    final name = fn is _Global ? fn.name : '?';
    switch (name) {
      case 'collections OrderedDict':
        return <Object?, Object?>{};
      case 'torch._utils _rebuild_tensor_v2':
        return _TensorRef(
          args[0] as _Storage,
          args[1] as int,
          (args[2] as List).cast<int>(),
          (args[3] as List).cast<int>(),
        );
      case 'torch._utils _rebuild_parameter':
        return args[0];
    }
    throw UnsupportedError('Checkpoint gọi hàm lạ: $name');
  }

  Object? load() {
    while (true) {
      final op = _u8();
      switch (op) {
        case 0x80: // PROTO
          _p++;
        case 0x2e: // STOP
          return _stack.removeLast();
        case 0x28: // MARK
          _stack.add(const _Mark());
        case 0x7d: // EMPTY_DICT
          _stack.add(<Object?, Object?>{});
        case 0x5d: // EMPTY_LIST
          _stack.add(<Object?>[]);
        case 0x29: // EMPTY_TUPLE
          _stack.add(<Object?>[]);
        case 0x4e: // NONE
          _stack.add(null);
        case 0x88: // NEWTRUE
          _stack.add(true);
        case 0x89: // NEWFALSE
          _stack.add(false);
        case 0x58: // BINUNICODE
          _stack.add(_utf8(_i32()));
        case 0x4b: // BININT1
          _stack.add(_u8());
        case 0x4d: // BININT2
          _stack.add(_u16());
        case 0x4a: // BININT
          _stack.add(_i32());
        case 0x8a: // LONG1
          final n = _u8();
          var v = 0;
          for (var i = 0; i < n; i++) {
            v |= _b[_p + i] << (8 * i);
          }
          if (n > 0 && n < 8 && _b[_p + n - 1] >= 128) v -= 1 << (8 * n);
          _p += n;
          _stack.add(v);
        case 0x47: // BINFLOAT
          _stack.add(_view.getFloat64((_p += 8) - 8));
        case 0x71: // BINPUT
          _memo[_u8()] = _stack.last;
        case 0x72: // LONG_BINPUT
          _memo[_i32()] = _stack.last;
        case 0x68: // BINGET
          _stack.add(_memo[_u8()]);
        case 0x6a: // LONG_BINGET
          _stack.add(_memo[_i32()]);
        case 0x63: // GLOBAL
          final module = _line();
          _stack.add(_Global('$module ${_line()}'));
        case 0x85: // TUPLE1
          _stack.add([_stack.removeLast()]);
        case 0x86: // TUPLE2
          final b = _stack.removeLast();
          final a = _stack.removeLast();
          _stack.add([a, b]);
        case 0x87: // TUPLE3
          final c = _stack.removeLast();
          final b = _stack.removeLast();
          final a = _stack.removeLast();
          _stack.add([a, b, c]);
        case 0x74: // TUPLE
          final items = _popMark();
          _stack.add(items);
        case 0x51: // BINPERSID
          final id = _stack.removeLast() as List;
          _stack.add(_Storage((id[1] as _Global).name, id[2] as String));
        case 0x52: // REDUCE
          final args = _stack.removeLast() as List<Object?>;
          _stack.add(_reduce(_stack.removeLast(), args));
        case 0x62: // BUILD: chỉ gắn thuộc tính phụ như _metadata
          _stack.removeLast();
        case 0x73: // SETITEM
          final v = _stack.removeLast();
          final k = _stack.removeLast();
          (_stack.last as Map<Object?, Object?>)[k] = v;
        case 0x75: // SETITEMS
          final kv = _popMark();
          _setItems(_stack.last as Map<Object?, Object?>, kv);
        case 0x61: // APPEND
          final v = _stack.removeLast();
          (_stack.last as List<Object?>).add(v);
        case 0x65: // APPENDS
          final items = _popMark();
          (_stack.last as List<Object?>).addAll(items);
        default:
          throw UnsupportedError(
            'Lệnh pickle chưa hỗ trợ: 0x${op.toRadixString(16)} tại ${_p - 1}',
          );
      }
    }
  }
}
