import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../enrollment/enroll.dart';

/// Bản release gọn: chỉ ARM64, chỉ model INT8, không có âm thanh mẫu (demo).
/// Ẩn lựa chọn FP32 và mọi nút cần âm thanh mẫu. Debug và profile vẫn hiện đủ.
/// Phía Kotlin dùng BuildConfig.RELEASE_LITE, đặt trong android/app/build.gradle.kts.
/// Build với --dart-define=RELEASE_FULL=true thì release đầy đủ như debug (vẫn chỉ ARM64).
const bool releaseLite = kReleaseMode && !bool.fromEnvironment('RELEASE_FULL');

const String appTitle = releaseLite && bool.fromEnvironment('TALK_AI')
    ? 'Talk AI'
    : 'Tách giọng';

/// Cài đặt dùng chung nhiều màn hình, lưu trên máy (phía Kotlin).
class AppSettings extends ChangeNotifier {
  AppSettings() {
    unawaited(_load());
  }

  static const _channel = MethodChannel('voice_extractor');
  bool _closed = false;

  /// Chế độ nhà phát triển: hiện chú thích kỹ thuật, số đo, Debug và phiên test đã lưu.
  /// Tắt chỉ là ẩn đi, không xóa dữ liệu nào.
  bool developer = false;

  /// Bốn bước xử lý trước khi tạo mẫu giọng.
  EnrollConfig enrollConfig = const EnrollConfig();

  /// Số giây ghi âm mẫu giọng và khoảng được chỉnh (lấy từ AppDefaults.kt).
  int recordSeconds = 12;
  int recordMinSeconds = 6;
  int recordMaxSeconds = 30;

  /// Số luồng ONNX của REAL-TSE và ECAPA, mặc định và số CPU khả dụng (lấy từ Kotlin).
  int separatorThreads = 2;
  int encoderThreads = 2;
  int defaultSeparatorThreads = 2;
  int defaultEncoderThreads = 2;
  int cores = 1;

  /// Debug ECAPA theo đoạn ở tab Tách giọng; chỉ chạy khi bật cả chế độ nhà phát triển.
  bool segmentProbe = false;

  Future<void> _load() async {
    final m = await _channel.invokeMapMethod<Object?, Object?>('appSettings');
    if (_closed) return;
    developer = m?['developer'] as bool? ?? false;
    recordSeconds = (m?['recordSeconds'] as num? ?? recordSeconds).toInt();
    final d = m?['defaults'] as Map<Object?, Object?>?;
    recordMinSeconds = (d?['recordMinSeconds'] as num? ?? recordMinSeconds)
        .toInt();
    recordMaxSeconds = (d?['recordMaxSeconds'] as num? ?? recordMaxSeconds)
        .toInt();
    enrollConfig = EnrollConfig.fromMap(m?['enroll'] as Map<Object?, Object?>?);
    _applyThreads(m, d);
    segmentProbe = m?['segmentProbe'] as bool? ?? false;
    notifyListeners();
  }

  void _applyThreads(Map<Object?, Object?>? m, Map<Object?, Object?>? d) {
    int read(Object? v, int fallback) => (v as num? ?? fallback).toInt();
    cores = read(m?['cores'], cores).clamp(1, 0x7fffffff).toInt();
    int limit(Object? v, int fallback) =>
        read(v, fallback).clamp(1, cores).toInt();
    defaultSeparatorThreads = limit(
      d?['separatorThreads'],
      defaultSeparatorThreads,
    );
    defaultEncoderThreads = limit(d?['encoderThreads'], defaultEncoderThreads);
    separatorThreads = limit(m?['separatorThreads'], defaultSeparatorThreads);
    encoderThreads = limit(m?['encoderThreads'], defaultEncoderThreads);
  }

  Future<void> setDeveloper(bool value) async {
    developer = value;
    notifyListeners();
    await _channel.invokeMethod<void>('setDeveloper', {'on': value});
  }

  /// [save] = false khi đang kéo thanh trượt: chỉ đổi số trên màn hình, thả tay mới lưu.
  Future<void> setEnrollConfig(EnrollConfig value, {bool save = true}) async {
    enrollConfig = value;
    notifyListeners();
    if (!save) return;
    await _channel.invokeMethod<void>('setEnrollConfig', {
      'config': value.toMap(),
    });
  }

  /// Kéo thanh trượt: đổi số hiện trên màn hình; [save] khi thả tay.
  Future<void> setRecordSeconds(int value, {bool save = false}) async {
    recordSeconds = value;
    notifyListeners();
    if (save) {
      await _channel.invokeMethod<void>('setEnrollSeconds', {'seconds': value});
    }
  }

  /// Kéo thanh trượt: đổi số hiện trên màn hình; [save] khi thả tay. Áp dụng từ phiên sau.
  Future<void> setModelThreads({
    int? separator,
    int? encoder,
    bool save = false,
  }) async {
    separatorThreads = separator ?? separatorThreads;
    encoderThreads = encoder ?? encoderThreads;
    notifyListeners();
    if (save) {
      await _channel.invokeMethod<void>('setModelThreads', {
        'separator': separatorThreads,
        'encoder': encoderThreads,
      });
    }
  }

  Future<void> setSegmentProbe(bool value) async {
    segmentProbe = value;
    notifyListeners();
    await _channel.invokeMethod<void>('setSegmentProbe', {'on': value});
  }

  Future<void> resetModelThreads() async {
    separatorThreads = defaultSeparatorThreads;
    encoderThreads = defaultEncoderThreads;
    notifyListeners();
    await _channel.invokeMethod<void>('resetModelThreads');
  }

  @override
  void dispose() {
    _closed = true;
    super.dispose();
  }
}
