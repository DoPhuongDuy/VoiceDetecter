// Chuyển checkpoint REAL-TSE `spk_emb_causal_100` sang ONNX cho ONNX Runtime.
//
// Cách dùng (avg_model.pt là file zip, giải nén bằng tar trước):
//   tar -xf avg_model.pt -C <thư mục>
//   dart run tool/model_export/export_onnx.dart <thư mục>/archive <thư mục ra>
//
// Kiến trúc dựng lại theo github.com/REAL-TSE/wesep-real-tse (Apache-2.0) và
// github.com/wenet-e2e/wespeaker (Apache-2.0).
import 'dart:io';
import 'dart:typed_data';

import 'onnx_writer.dart';
import 'torch_checkpoint.dart';

const _layers = 6, _bands = 32, _feat = 128, _hidden = 256, _bins = 257;
const _eps32 = 1.1920928955078125e-07;
const _bandWidths = [
  3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, //
  6, 6, 6, 6, 6, 6, 6, 6, 6, 6, 16, 16, 16, 16, 16, 64, 8,
];

void main(List<String> args) {
  if (args.length != 2) {
    stderr.writeln('Cần 2 tham số: <thư mục archive> <thư mục ra>');
    exit(64);
  }
  final ckpt = TorchCheckpoint.open(args[0]);
  exportEncoder(ckpt, '${args[1]}/speaker_encoder.onnx');
  exportSeparator(ckpt, '${args[1]}/separator_fp32.onnx', quantize: false);
  exportSeparator(ckpt, '${args[1]}/separator_int8.onnx', quantize: true);
}

Tensor _squeezeConv(Tensor t) => Tensor(t.shape.sublist(0, 2), t.data);

/// Bộ tách giọng, chạy được theo từng đoạn nhờ trạng thái LSTM vào/ra.
///
/// Vào: spec (T, 2, 257) là phổ thực/ảo, embedding (1, 192), h và c (6, 32, 256).
/// Ra: mask phức (T, 2, 257) cùng h và c mới.
void exportSeparator(TorchCheckpoint ckpt, String path, {required bool quantize}) {
  Tensor p(String k) => ckpt.read('models/0/sep_model.$k');
  final g = OnnxGraph('causal_bsrnn');
  final spec = g.input('spec', ['T', 2, _bins]);
  final emb = g.input('embedding', [1, 192]);
  final h = g.input('h', [_layers, _bands, _hidden]);
  final c = g.input('c', [_layers, _bands, _hidden]);

  String layerNorm(String x, Tensor scale, Tensor bias, double eps) => g.op(
    'LayerNormalization',
    [x, g.floats(scale.shape, scale.data), g.floats(bias.shape, bias.data)],
    {'axis': -1, 'epsilon': eps},
  );

  // Chia băng tần, chuẩn hóa và chiếu mỗi băng về 128 chiều.
  final axis1 = g.ints([1]);
  final bandFeatures = <String>[];
  var start = 0;
  for (var i = 0; i < _bands; i++) {
    final bw = _bandWidths[i];
    var x = g.reshape(g.slice(spec, 2, start, start + bw), [-1, 2 * bw]);
    final key = 'subband_norm.BN.$i';
    x = layerNorm(x, p('$key.0.weight'), p('$key.0.bias'), _eps32);
    x = g.linear(x, _squeezeConv(p('$key.1.weight')), p('$key.1.bias'));
    bandFeatures.add(g.op('Unsqueeze', [x, axis1]));
    start += bw;
  }
  if (start != _bins) throw StateError('Các băng không phủ đủ $_bins bin');
  var x = g.concat(bandFeatures, 1); // (T, 32, 128)

  // Trộn đặc trưng người nói bằng phép nhân.
  const fuse = 'models/0/spk_ft.spkemb.fusionLayer.fc.linear';
  x = g.mul(x, g.linear(emb, ckpt.read('$fuse.weight'), ckpt.read('$fuse.bias')));

  final hOut = <String>[], cOut = <String>[];
  for (var i = 0; i < _layers; i++) {
    final key = 'separator.separation.$i';
    List<Tensor> rnn(String name, [String suffix = '']) => [
      for (final w in ['weight_ih', 'weight_hh', 'bias_ih', 'bias_hh'])
        p('$key.$name.rnn.${w}_l0$suffix'),
    ];

    // LSTM một chiều theo thời gian, giữ trạng thái qua các đoạn.
    final timeIn = layerNorm(
      x,
      p('$key.band_rnn.norm.weight'),
      p('$key.band_rnn.norm.bias'),
      1e-5,
    );
    final time = g.lstm(
      timeIn,
      [rnn('band_rnn')],
      h0: g.slice(h, 0, i, i + 1),
      c0: g.slice(c, 0, i, i + 1),
      quantize: quantize,
    );
    hOut.add(time[1]);
    cOut.add(time[2]);
    x = g.add(
      x,
      g.linear(
        g.op('Squeeze', [time[0], axis1]),
        p('$key.band_rnn.proj.weight'),
        p('$key.band_rnn.proj.bias'),
      ),
    );

    // LSTM hai chiều theo băng tần. GroupNorm(1) chuẩn hóa trên (băng, đặc trưng).
    Tensor tile(Tensor t) => Tensor(
      [_bands, _feat],
      Float32List.fromList([for (var b = 0; b < _bands; b++) ...t.data]),
    );
    final scale = tile(p('$key.band_comm.norm.weight'));
    final bias = tile(p('$key.band_comm.norm.bias'));
    final bandIn = g.op(
      'LayerNormalization',
      [x, g.floats(scale.shape, scale.data), g.floats(bias.shape, bias.data)],
      {'axis': -2, 'epsilon': 1e-5},
    );
    final band = g.lstm(
      g.transpose(bandIn, [1, 0, 2]),
      [rnn('band_comm'), rnn('band_comm', '_reverse')],
      quantize: quantize,
    );
    // (32, 2, T, 256) -> (T, 32, 512)
    final joined = g.reshape(g.transpose(band[0], [2, 0, 1, 3]), [-1, _bands, 2 * _hidden]);
    x = g.add(
      x,
      g.linear(joined, p('$key.band_comm.proj.weight'), p('$key.band_comm.proj.bias')),
    );
  }

  final masks = <String>[];
  for (var i = 0; i < _bands; i++) {
    final bw = _bandWidths[i];
    final key = 'band_masker.mask.$i';
    var m = g.reshape(g.slice(x, 1, i, i + 1), [-1, _feat]);
    m = layerNorm(m, p('$key.0.weight'), p('$key.0.bias'), _eps32);
    for (final layer in [1, 3, 5]) {
      m = g.linear(m, _squeezeConv(p('$key.$layer.weight')), p('$key.$layer.bias'));
      if (layer != 5) m = g.op('Tanh', [m]);
    }
    final value = g.slice(m, 1, 0, 2 * bw);
    final gate = g.op('Sigmoid', [g.slice(m, 1, 2 * bw, 4 * bw)]);
    masks.add(g.reshape(g.mul(value, gate), [-1, 2, bw]));
  }
  g
    ..output(g.concat(masks, 2), 'mask', ['T', 2, _bins])
    ..output(g.concat(hOut, 0), 'h_out', [_layers, _bands, _hidden])
    ..output(g.concat(cOut, 0), 'c_out', [_layers, _bands, _hidden])
    ..save(path);
}

/// WeSpeaker ECAPA-TDNN c512. Vào: fbank đã trừ trung bình (1, T, 80).
void exportEncoder(TorchCheckpoint ckpt, String path) {
  Tensor p(String k) => ckpt.read('models/0/spk_ft.encoder.spk_model.$k');
  final g = OnnxGraph('ecapa_tdnn');
  String raw(Tensor t) => g.floats(t.shape, t.data);

  String conv(String x, String key, {int dilation = 1}) {
    final w = p('$key.weight');
    final pad = (w.shape[2] - 1) ~/ 2 * dilation;
    return g.op('Conv', [x, raw(w), raw(p('$key.bias'))], {
      'kernel_shape': [w.shape[2]],
      'dilations': [dilation],
      'pads': [pad, pad],
    });
  }

  String norm(String x, String key) => g.op('BatchNormalization', [
    x,
    for (final k in ['weight', 'bias', 'running_mean', 'running_var']) raw(p('$key.$k')),
  ], {'epsilon': 1e-5});

  String convReluNorm(String x, String key) =>
      norm(g.op('Relu', [conv(x, '$key.conv')]), '$key.bn');

  String block(String input, String key, int dilation) {
    var x = convReluNorm(input, '$key.0');
    String part(int i) => g.slice(x, 1, i * 64, (i + 1) * 64);
    final outs = <String>[];
    var sp = part(0);
    for (var i = 0; i < 7; i++) {
      if (i > 0) sp = g.add(sp, part(i));
      sp = conv(sp, '$key.1.convs.$i', dilation: dilation);
      sp = norm(g.op('Relu', [sp]), '$key.1.bns.$i');
      outs.add(sp);
    }
    outs.add(part(7));
    x = convReluNorm(g.concat(outs, 1), '$key.2');
    var se = g.op('ReduceMean', [x], {'axes': [2], 'keepdims': 0});
    se = g.op('Relu', [g.linear(se, p('$key.3.linear1.weight'), p('$key.3.linear1.bias'))]);
    se = g.op('Sigmoid', [g.linear(se, p('$key.3.linear2.weight'), p('$key.3.linear2.bias'))]);
    return g.add(input, g.mul(x, g.op('Unsqueeze', [se, g.ints([2])])));
  }

  final fbank = g.input('fbank', [1, 'T', 80]);
  final l1 = convReluNorm(g.transpose(fbank, [0, 2, 1]), 'layer1');
  final l2 = block(l1, 'layer2.se_res2block', 2);
  final l3 = block(l2, 'layer3.se_res2block', 3);
  final l4 = block(l3, 'layer4.se_res2block', 4);
  final x = g.op('Relu', [conv(g.concat([l2, l3, l4], 1), 'conv')]);

  // Gộp thống kê có chú ý (ASTP) kèm ngữ cảnh toàn cục.
  final mean = g.op('ReduceMean', [x], {'axes': [2], 'keepdims': 1});
  final diff = g.op('Sub', [x, mean]);
  final axis2 = g.ints([2]);
  final sumSq = g.op('ReduceSum', [g.mul(diff, diff), axis2], {'keepdims': 1});
  final shape = g.op('Shape', [x]);
  final frames = g.op('Cast', [g.op('Gather', [shape, g.scalarInt(2)])], {'to': 1});
  final variance = g.op('Div', [sumSq, g.op('Sub', [frames, g.scalar(1)])]);
  final std = g.op('Sqrt', [g.add(variance, g.scalar(1e-7))]);
  final context = g.concat([
    x,
    g.op('Expand', [mean, shape]),
    g.op('Expand', [std, shape]),
  ], 1);
  final attention = g.op('Softmax', [
    conv(g.op('Tanh', [conv(context, 'pool.linear1')]), 'pool.linear2'),
  ], {'axis': 2});
  String weighted(String v) =>
      g.op('ReduceSum', [g.mul(attention, v), axis2], {'keepdims': 0});
  final mu = weighted(x);
  final spread = g.op('Sub', [weighted(g.mul(x, x)), g.mul(mu, mu)]);
  final sigma = g.op('Sqrt', [g.op('Max', [spread, g.scalar(1e-7)])]);

  final pooled = norm(g.concat([mu, sigma], 1), 'bn');
  g
    ..output(g.linear(pooled, p('linear.weight'), p('linear.bias')), 'embedding', [1, 192])
    ..save(path);
}
