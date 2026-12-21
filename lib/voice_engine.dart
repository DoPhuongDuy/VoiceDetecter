import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

enum EngineState { idle, enrolling, recording, demo, conversing, processing }

/// Một luồng sự kiện dùng chung cho mọi màn hình, vì phía Android chỉ giữ một người nghe.
final Stream<Object?> voiceEvents = const EventChannel(
  'voice_extractor/events',
).receiveBroadcastStream();

enum SeparatorModel { int8, fp32 }

class SeparationResult {
  SeparationResult.fromMap(Map<Object?, Object?> m)
    : seconds = m['seconds']! as double,
      realTimeFactor = m['rtf']! as double,
      latencyMs = m['latencyMs']! as int,
      liveDelayMs = m['liveDelayMs'] as int?,
      similarityBefore = m['similarityBefore'] as double?,
      similarityAfter = m['similarityAfter'] as double?,
      sdrBefore = m['sdrBefore'] as double?,
      sdrAfter = m['sdrAfter'] as double?,
      originalWave = (m['originalWave']! as List).cast<double>(),
      separatedWave = (m['separatedWave']! as List).cast<double>();

  final double seconds;

  /// Thời gian xử lý chia cho thời lượng âm thanh; dưới 1 là kịp thời gian thực.
  final double realTimeFactor;
  final int latencyMs;

  /// 95% thời gian chạy trực tiếp, tiếng ra không trễ hơn mức này.
  final int? liveDelayMs;

  /// Độ giống với giọng đã đăng ký; null khi đoạn đó gần như không có tiếng.
  final double? similarityBefore;
  final double? similarityAfter;

  /// Chỉ có với mẫu dựng sẵn, vì cần bản gốc sạch để so.
  final double? sdrBefore;
  final double? sdrAfter;
  final List<double> originalWave;
  final List<double> separatedWave;
}

/// Sóng âm của vài giây gần nhất trong lúc đang tách trực tiếp.
class LiveView {
  static const points = 160;

  List<double> original = List.filled(points, 0);
  List<double> separated = List.filled(points, 0);
  int? delayMs;
  bool audible = false;

  static List<double> _scroll(List<double> old, List<double> added) {
    final all = [...old, ...added];
    return all.sublist(all.length - points);
  }

  void add(Map<Object?, Object?> e) {
    original = _scroll(original, (e['original']! as List).cast<double>());
    separated = _scroll(separated, (e['separated']! as List).cast<double>());
    delayMs = e['delayMs']! as int;
    audible = e['audible']! as bool;
  }
}

/// Cầu nối tới phần Kotlin và trạng thái cho giao diện.
class VoiceEngine extends ChangeNotifier {
  VoiceEngine() {
    _events = voiceEvents.listen(_onEvent, onError: (Object e) => _setError('$e'));
    unawaited(_loadEnrollment());
  }

  static const enrollSeconds = 12;
  static const maxTakeSeconds = 60;
  static const _channel = MethodChannel('voice_extractor');

  late final StreamSubscription<Object?> _events;
  Timer? _ticker;

  EngineState state = EngineState.idle;
  SeparatorModel model = SeparatorModel.int8;
  bool enrolled = false;
  double level = 0;
  int elapsed = 0;
  bool playing = false;
  bool listenLive = true;
  LiveView live = LiveView();
  bool listeningToSeparated = true;
  double position = 0;
  SeparationResult? result;
  String? error;

  bool get busy => state != EngineState.idle;

  Future<void> _loadEnrollment() async {
    enrolled = await _channel.invokeMethod<bool>('isEnrolled') ?? false;
    notifyListeners();
    await _call('prepare', {'model': model.name});
  }

  void _setError(String? message) {
    error = message;
    notifyListeners();
  }

  void _onEvent(Object? event) {
    final e = event! as Map<Object?, Object?>;
    switch (e['type']) {
      case 'state':
        final next = EngineState.values.byName(e['value']! as String);
        if (next == EngineState.recording || next == EngineState.demo) live = LiveView();
        state = next;
        enrolled = e['enrolled']! as bool;
        level = 0;
        _restartTicker();
      case 'live':
        live.add(e);
      case 'level':
        level = e['value']! as double;
      case 'position':
        if (!playing) return;
        position = e['value']! as double;
      case 'playbackDone':
        playing = false;
        position = 0;
      case 'result':
        result = SeparationResult.fromMap(e);
        listeningToSeparated = true;
        position = 0;
      case 'error':
        error = e['message'] as String?;
    }
    notifyListeners();
  }

  void _restartTicker() {
    _ticker?.cancel();
    _ticker = null;
    elapsed = 0;
    final limit = switch (state) {
      EngineState.enrolling => enrollSeconds,
      EngineState.recording => maxTakeSeconds,
      _ => null,
    };
    if (limit == null) return;
    _ticker = Timer.periodic(const Duration(seconds: 1), (_) {
      elapsed++;
      notifyListeners();
      if (elapsed >= limit) {
        unawaited(state == EngineState.enrolling ? finishEnroll() : finishTake());
      }
    });
  }

  Future<void> _call(String method, [Map<String, Object?>? args]) async {
    error = null;
    try {
      await _channel.invokeMethod<void>(method, args);
    } on PlatformException catch (e) {
      _setError(e.message ?? e.code);
    }
  }

  Future<void> _withMicrophone(Future<void> Function() action) async {
    if (await _channel.invokeMethod<bool>('requestMicrophone') ?? false) {
      _markStopped();
      await action();
    } else {
      _setError('Cần quyền micro để thu âm. Bật quyền này trong phần cài đặt của app.');
    }
  }

  void _markStopped() {
    playing = false;
    position = 0;
  }

  Future<void> startEnroll() => _withMicrophone(() => _call('startEnroll'));

  Future<void> finishEnroll() => _call('finishEnroll');

  Future<void> forgetVoice() => _call('forgetVoice');

  Future<void> startTake() => _withMicrophone(
    () => _call('startTake', {'model': model.name, 'listen': listenLive}),
  );

  Future<void> finishTake() => _call('finishTake');

  Future<void> runDemo() {
    _markStopped();
    return _call('runDemo', {'model': model.name, 'listen': listenLive});
  }

  void selectModel(SeparatorModel value) {
    model = value;
    notifyListeners();
    unawaited(_call('prepare', {'model': value.name}));
  }

  void setListenLive({required bool value}) {
    listenLive = value;
    notifyListeners();
  }

  Future<void> selectTrack({required bool separated}) async {
    listeningToSeparated = separated;
    notifyListeners();
    if (playing) await _call('play', {'separated': separated});
  }

  Future<void> togglePlayback() async {
    if (playing) {
      _markStopped();
      notifyListeners();
      await _call('stopPlayback');
    } else {
      playing = true;
      notifyListeners();
      await _call('play', {'separated': listeningToSeparated});
      if (error != null) playing = false;
    }
  }

  @override
  void dispose() {
    _ticker?.cancel();
    unawaited(_events.cancel());
    super.dispose();
  }
}
