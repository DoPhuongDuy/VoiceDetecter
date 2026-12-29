import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../separation/voice_engine.dart';

/// Trạng thái kết nối chat (dựng khi mở tab Trò chuyện, giữ tới khi thoát app).
enum ChatLink { none, connecting, ready, failed }

/// Việc app đang làm trong lúc trò chuyện.
enum ConversationPhase { listening, hearing, thinking, speaking }

class ChatMessage {
  const ChatMessage({
    required this.fromUser,
    required this.text,
    this.sent = true,
    this.pause = false,
    this.voice = false,
    this.language,
    this.replyId,
    this.isNote = false,
  });

  final bool fromUser;
  final String text;

  /// Với lời người dùng: false khi đang tạm dừng nên không gửi cho chatbot.
  final bool sent;

  /// Với lời chatbot: true khi chatbot gọi tool tạm dừng.
  final bool pause;

  /// Với lời người dùng: true khi đã gửi thẳng âm thanh cho chatbot.
  final bool voice;

  /// Với lời chatbot: mã ngôn ngữ chatbot dùng để trả lời (vi, en...).
  final String? language;

  /// Với lời chatbot: mã câu trả lời (dùng khi lưu vào Kho học tập).
  final String? replyId;

  /// Dòng thông báo nhỏ của app (ví dụ: đã lưu từ vào Kho học tập), không phải lời ai nói.
  final bool isNote;
}

/// Trạng thái màn hình trò chuyện.
class ConversationController extends ChangeNotifier {
  ConversationController() {
    _events = voiceEvents.listen(
      _onEvent,
      onError: (Object e) => _setError('$e'),
    );
    unawaited(_load());
  }

  static const _channel = MethodChannel('voice_extractor');
  late final StreamSubscription<Object?> _events;

  bool enrolled = false;
  String? keyHint;
  // Giá trị tạm; model thật (và mặc định khi cài mới) lấy từ Kotlin, xem AppDefaults.kt.
  String model = '';
  List<String> models = const [];
  bool saving = false;

  bool running = false;
  bool busyElsewhere = false;
  ConversationPhase phase = ConversationPhase.listening;
  bool paused = false;

  /// Đã nhường micro cho ứng dụng khác; sẽ tự lấy lại khi micro rảnh.
  bool micYielded = false;
  double voice = 0;
  int silenceMs = 700; // tạm, đọc từ AppDefaults.kt lúc khởi động

  /// Lọc tiếng người khác lọt qua tách giọng, theo từng câu (mặc định bật).
  bool leakGate = true;

  /// Bộ lọc âm thanh đang bật (chỉnh trong Cài đặt).
  bool highPass = false;
  bool rnnoise = false;

  /// Đọc lại các cài đặt chỉnh trong Cài đặt (bộ lọc, lọc tiếng lọt) để hiện dòng "Đang dùng".
  Future<void> refreshSettings() async {
    final filters = await _channel.invokeMapMethod<String, Object?>('filters');
    highPass = filters?['highPass'] as bool? ?? false;
    rnnoise = filters?['rnnoise'] as bool? ?? false;
    leakGate = await _channel.invokeMethod<bool>('leakGate') ?? true;
    notifyListeners();
  }

  /// Những thứ sẽ được dùng khi bắt đầu trò chuyện (chỉ liệt kê cái đang bật).
  List<String> get activeFeatures => [
    'Tách giọng int8',
    if (highPass) 'Lọc thông cao 80 Hz',
    if (rnnoise) 'RNNoise',
    if (leakGate) 'Lọc tiếng lọt (ECAPA khi nghi ngờ)',
    'Silero VAD',
    'STT Sherpa trên máy',
    sendAudio ? 'Gửi giọng nói cho Gemini' : 'Gửi văn bản cho Gemini',
  ];

  /// Tốc độ đọc câu trả lời (1 = bình thường).
  double speechRate = 1.0;

  /// true: gửi thẳng giọng nói (đã tách) cho Gemini; false: gửi văn bản ASR chép được.
  bool sendAudio = false;
  final List<ChatMessage> messages = [];
  String? error;
  String? warning;

  /// Lời đang được ASR chép, cập nhật liên tục trong lúc bạn nói.
  String partial = '';

  bool get hasKey => keyHint != null;

  ChatLink link = ChatLink.none;
  String? linkModel;
  int linkLatencyMs = 0;
  String? linkMessage;

  bool get connected => link == ChatLink.ready;
  bool _wantConnection = false;

  void _applyLink(Map<Object?, Object?> s) {
    link = ChatLink.values.byName(s['state']! as String);
    linkModel = s['model'] as String?;
    linkLatencyMs = (s['latencyMs'] as num?)?.toInt() ?? 0;
    linkMessage = s['message'] as String?;
  }

  /// Mở kết nối chat (gọi khi người dùng vào tab Trò chuyện). Đã kết nối thì không làm lại, trừ khi [force].
  Future<void> connect({bool force = false}) async {
    unawaited(refreshSettings());
    _wantConnection = true;
    if (!hasKey) return;
    await _call('connectChat', {'force': force});
  }

  Future<void> _load() async {
    try {
      enrolled = await _channel.invokeMethod<bool>('isEnrolled') ?? false;
      leakGate = await _channel.invokeMethod<bool>('leakGate') ?? true;
      final app = await _channel.invokeMapMethod<String, Object?>(
        'appSettings',
      );
      if (app?['defaults'] case final Map<Object?, Object?> d) {
        silenceMs = (d['silenceMs']! as num).toInt();
        sendAudio = d['sendAudio']! as bool;
      }
      _applyStatus(
        await _channel.invokeMapMethod<String, Object?>('geminiStatus'),
      );
      final link = await _channel.invokeMapMethod<String, Object?>(
        'chatStatus',
      );
      if (link != null) _applyLink(link);
      if (_wantConnection) unawaited(connect());
    } on PlatformException catch (e) {
      error = e.message;
    }
    notifyListeners();
  }

  void _applyStatus(Map<String, Object?>? status) {
    if (status == null) return;
    keyHint = status['keyHint'] as String?;
    model = status['model'] as String? ?? model;
    models = (status['models'] as List?)?.cast<String>() ?? const [];
    speechRate = (status['speechRate'] as num?)?.toDouble() ?? speechRate;
  }

  void _setError(String? message) {
    error = message;
    notifyListeners();
  }

  void _onEvent(Object? event) {
    final e = event! as Map<Object?, Object?>;
    switch (e['type']) {
      case 'state':
        final state = e['value']! as String;
        enrolled = e['enrolled']! as bool;
        running = state == EngineState.conversing.name;
        busyElsewhere = !running && state != EngineState.idle.name;
        if (!running) voice = 0;
      case 'phase':
        phase = ConversationPhase.values.byName(e['value']! as String);
        paused = e['paused']! as bool;
        micYielded = e['micYielded'] as bool? ?? false;
      case 'vad':
        voice = e['value']! as double;
      case 'connection':
        _applyLink(e);
      case 'partial':
        partial = e['text']! as String;
      case 'utterance':
        partial = '';
        messages.add(
          ChatMessage(
            fromUser: true,
            text: e['text']! as String,
            sent: e['sent']! as bool,
            voice: e['voice'] as bool? ?? false,
          ),
        );
      case 'reply':
        messages.add(
          ChatMessage(
            fromUser: false,
            text: e['text']! as String,
            pause: e['pause']! as bool,
            language: e['language'] as String?,
            replyId: e['replyId'] as String?,
          ),
        );
      case 'learningNote' || 'leakNote':
        messages.add(
          ChatMessage(
            fromUser: false,
            text: e['message']! as String,
            isNote: true,
          ),
        );
      case 'warning':
        warning = e['message'] as String?;
      case 'conversationError':
        error = e['message'] as String?;
      case 'error':
        if (!running) return;
        error = e['message'] as String?;
      default:
        return;
    }
    notifyListeners();
  }

  Future<bool> _call(String method, [Map<String, Object?>? args]) async {
    error = null;
    try {
      await _channel.invokeMethod<void>(method, args);
      return true;
    } on PlatformException catch (e) {
      _setError(e.message ?? e.code);
      return false;
    }
  }

  /// Lưu key mới (hoặc chỉ đổi model khi [key] là null) sau khi Gemini xác nhận.
  Future<void> save({String? key, String? model}) async {
    saving = true;
    error = null;
    notifyListeners();
    try {
      _applyStatus(
        await _channel.invokeMapMethod<String, Object?>('saveGemini', {
          'key': key,
          'model': model,
        }),
      );
    } on PlatformException catch (e) {
      error = e.message;
    }
    saving = false;
    notifyListeners();
    // Key hoặc model mới: dò lại model và kết nối lại.
    if (error == null) await connect(force: true);
  }

  Future<void> forgetKey() async {
    if (await _call('forgetGemini')) {
      keyHint = null;
      models = const [];
      notifyListeners();
    }
  }

  /// Đổi tốc độ đọc; lưu lại và áp dụng từ câu trả lời kế tiếp, kể cả khi đang trò chuyện.
  void setSpeechRate(double value) {
    speechRate = value;
    notifyListeners();
  }

  Future<void> saveSpeechRate() =>
      _call('setSpeechRate', {'value': speechRate});

  Future<void> setLeakGate(bool value) async {
    leakGate = value;
    notifyListeners();
    await _call('setLeakGate', {'on': value});
  }

  void setSilence(int value) {
    silenceMs = value;
    notifyListeners();
  }

  /// [selfTest]: máy tự đọc câu thử thay cho micro, để kiểm tra cả chuỗi xử lý.
  Future<void> start({bool selfTest = false, String? script}) async {
    if (!selfTest &&
        !(await _channel.invokeMethod<bool>('requestMicrophone') ?? false)) {
      _setError(
        'Cần quyền micro để trò chuyện. Bật quyền này trong phần cài đặt của app.',
      );
      return;
    }
    await refreshSettings();
    // Để thông báo khi chạy nền (nhường/lấy lại micro) hiện được; từ chối thì vẫn trò chuyện bình thường.
    await _channel.invokeMethod<bool>('requestNotifications');
    messages.clear();
    partial = '';
    micYielded = false;
    warning = null;
    paused = false;
    phase = ConversationPhase.listening;
    await _call('startConversation', {
      'model': SeparatorModel.int8.name,
      'silenceMs': silenceMs,
      'selfTest': selfTest,
      'sendAudio': sendAudio,
      'script': script,
    });
  }

  Future<void> stop() => _call('stopConversation');

  /// Đổi giữa gửi văn bản và gửi giọng nói; đổi được cả khi đang trò chuyện.
  Future<void> setSendAudio(bool value) async {
    sendAudio = value;
    notifyListeners();
    if (running) await _call('setSendAudio', {'value': value});
  }

  @override
  void dispose() {
    unawaited(_events.cancel());
    super.dispose();
  }
}
