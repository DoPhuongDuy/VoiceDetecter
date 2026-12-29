import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../enrollment/enroll.dart';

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
    notifyListeners();
  }

  Future<void> setDeveloper(bool value) async {
    developer = value;
    notifyListeners();
    await _channel.invokeMethod<void>('setDeveloper', {'on': value});
  }

  Future<void> setEnrollConfig(EnrollConfig value) async {
    enrollConfig = value;
    notifyListeners();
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

  @override
  void dispose() {
    _closed = true;
    super.dispose();
  }
}
