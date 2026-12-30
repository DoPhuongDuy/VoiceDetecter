import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../storage/test_data.dart';
import 'segment_probe.dart';

enum EngineState {
  idle,
  countdown,
  enrolling,
  recording,
  demo,
  conversing,
  processing,
}

/// Một luồng sự kiện dùng chung cho mọi màn hình, vì phía Android chỉ giữ một người nghe.
final Stream<Object?> voiceEvents = const EventChannel('voice_extractor/events')
    .receiveBroadcastStream();

enum SeparatorModel { int8, fp32 }

/// Mở trình chọn file âm thanh của Android. Trả về null nếu người dùng hủy.
Future<({String uri, String name})?> pickAudioFile() async {
  final m = await const MethodChannel('voice_extractor')
      .invokeMapMethod<String, Object?>('pickAudio');
  if (m == null) return null;
  return (
    uri: m['uri']! as String,
    name: m['name'] as String? ?? 'tệp âm thanh',
  );
}

class SeparationResult {
  SeparationResult.fromMap(Map<Object?, Object?> m)
    : seconds = _d(m['seconds'])!,
      realTimeFactor = _d(m['rtf'])!,
      latencyMs = (m['latencyMs']! as num).toInt(),
      liveDelayMs = (m['liveDelayMs'] as num?)?.toInt(),
      similarityBefore = _d(m['similarityBefore']),
      similarityAfter = _d(m['similarityAfter']),
      sdrBefore = _d(m['sdrBefore']),
      sdrAfter = _d(m['sdrAfter']),
      profileName = (m['profile'] as Map?)?['name'] as String?,
      profileLabel = (m['profile'] as Map?)?['label'] as String?,
      source = m['source'] as String?,
      sessionId = m['sessionId'] as String?,
      mismatch = m['mismatch'] as bool? ?? false,
      highPass = m['highPass'] as bool? ?? false,
      rnnoise = m['rnnoise'] as bool? ?? false,
      inputGain = InputGainInfo.tryParse(m['inputGain']),
      denoiseRtf = _d(m['denoiseRtf']),
      leakGate = m['leakGate'] as bool? ?? false,
      answer = (m['answer'] as String?)?.trim().isEmpty ?? true
          ? null
          : (m['answer'] as String).trim(),
      utterancesSkipped = m['utterancesSkipped'] as bool? ?? false,
      segmentProbe = ProbeReport.tryParse(m['segmentProbe']),
      segmentProbePending = m['segmentProbePending'] as bool? ?? false,
      utterances = [
        for (final x in (m['utterances'] as List?) ?? const [])
          UtteranceCheck.fromMap(x as Map<Object?, Object?>),
      ],
      matches = [
        for (final x in (m['matches'] as List?) ?? const [])
          SpeakerMatch.fromMap(x as Map<Object?, Object?>),
      ],
      originalWave = [
        for (final v in m['originalWave']! as List) (v as num).toDouble(),
      ],
      separatedWave = [
        for (final v in m['separatedWave']! as List) (v as num).toDouble(),
      ];

  static double? _d(Object? v) => (v as num?)?.toDouble();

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

  /// Mẫu giọng đã dùng để tách.
  final String? profileName;
  final String? profileLabel;
  final String? source;
  final String? sessionId;

  /// Kết quả giống từng mẫu giọng tới đâu, giống nhất đứng đầu.
  final List<SpeakerMatch> matches;

  /// Kết quả giống người khác hơn người đã chọn: có thể tách nhầm người.
  final bool mismatch;

  /// Bộ lọc đã dùng: thông cao 80 Hz trước REAL-TSE, RNNoise sau REAL-TSE.
  final bool highPass;
  final bool rnnoise;

  /// Khuếch đại / limiter trước REAL-TSE đã dùng; null với phiên cũ.
  final InputGainInfo? inputGain;

  /// Thời gian RNNoise chạy chia cho thời lượng âm thanh; null khi không dùng.
  final double? denoiseRtf;

  /// Lúc tách có bật lọc tiếng lọt không.
  final bool leakGate;

  /// Đáp án người dùng nhập (chữ đúng đã nói) để so với chữ STT; đi theo khi tách lại phiên.
  String? answer;

  /// Từng câu VAD chốt: quyết định lọc tiếng lọt và chữ STT (chạy trên máy, giống chuỗi Trò chuyện).
  final List<UtteranceCheck> utterances;

  /// Phiên chạy lúc tắt chế độ nhà phát triển nên chưa phân tích từng câu.
  final bool utterancesSkipped;

  /// Debug ECAPA theo đoạn; null với phiên cũ hoặc khi không bật.
  ProbeReport? segmentProbe;

  /// Đang chạy Debug ECAPA theo đoạn cho kết quả này (số liệu tới sau).
  bool segmentProbePending;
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
    _events = voiceEvents.listen(
      _onEvent,
      onError: (Object e) => _setError('$e'),
    );
    unawaited(_loadEnrollment());
  }

  static const maxTakeSeconds = 60;
  static const _channel = MethodChannel('voice_extractor');

  late final StreamSubscription<Object?> _events;
  Timer? _ticker;

  EngineState state = EngineState.idle;
  // Giá trị tạm; mặc định thật đọc từ AppDefaults.kt lúc khởi động.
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

  /// Cảnh báo của phần tách âm (mẫu quá giống nhau, tách nhầm người).
  String? warning;

  /// Các mẫu giọng đã lưu và mẫu đang chọn.
  List<VoiceProfile> profiles = const [];
  String? selectedProfileId;

  /// Các phiên test đã lưu, mới nhất trước.
  List<SavedSession> sessions = const [];

  /// Thư mục chứa dữ liệu test trên máy (để chép ra máy tính).
  String? testDataDir;

  /// Tệp đang được phát (bản đăng ký hoặc tệp trong trang Tệp âm thanh).
  String? playingFile;

  /// Lọc thông cao 80 Hz trước REAL-TSE. Phần đăng ký giọng có cấu hình riêng.
  bool highPass = false;

  /// RNNoise sau REAL-TSE để dọn tiếng ồn còn sót.
  bool rnnoise = false;

  /// Khuếch đại trước REAL-TSE (sau thông cao) và limiter chống vỡ tiếng; chỉ cho tab Tách giọng.
  bool inputGain = false;
  int inputGainDb = 6;
  bool limiter = false;

  /// Sau REAL-TSE chia lại mức đã khuếch đại (mặc định tắt).
  bool gainRestore = false;

  /// Khoảng khuếch đại trên thanh trượt (0–40 dB, mỗi nấc 1 dB), giống Kotlin InputGainSettings.
  static const gainMaxDb = 40;

  /// Lọc tiếng người khác lọt qua tách giọng (dùng cho cả Trò chuyện).
  bool leakGate = true;

  /// Cài đặt đang dùng cho phần thử tách giọng (chỉ liệt kê cái đang bật).
  List<String> get activeFeatures => [
    'Tách giọng ${model.name}',
    if (highPass) 'Lọc thông cao 80 Hz',
    if (inputGain) 'Khuếch đại +$inputGainDb dB',
    if (limiter) 'Limiter',
    if (rnnoise) 'RNNoise',
    if (leakGate) 'Lọc tiếng lọt',
    if (listenLive) 'Nghe trực tiếp',
  ];

  /// Tệp tạm của câu đang nghe riêng (để hiện nút dừng đúng câu).
  String? clipPath;

  /// Demo dựng sẵn: tách giọng nam (male) hay giọng nữ (female).
  String demoVoice = 'male';

  VoiceProfile? get selectedProfile =>
      profiles.where((p) => p.id == selectedProfileId).firstOrNull;

  bool get busy => state != EngineState.idle;

  Future<void> _loadEnrollment() async {
    enrolled = await _channel.invokeMethod<bool>('isEnrolled') ?? false;
    _applyProfiles(await _channel.invokeMapMethod<String, Object?>('profiles'));
    testDataDir = await _channel.invokeMethod<String>('testDataDir');
    final app = await _channel.invokeMapMethod<String, Object?>('appSettings');
    if (app?['defaults'] case final Map<Object?, Object?> d) {
      model = SeparatorModel.values.byName(d['separatorModel']! as String);
      listenLive = d['listenLive']! as bool;
    }
    final filters = await _channel.invokeMapMethod<String, Object?>('filters');
    highPass = filters?['highPass'] as bool? ?? false;
    rnnoise = filters?['rnnoise'] as bool? ?? false;
    leakGate = await _channel.invokeMethod<bool>('leakGate') ?? true;
    final gain = await _channel.invokeMapMethod<String, Object?>('inputGain');
    inputGain = gain?['on'] as bool? ?? false;
    inputGainDb = (gain?['db'] as num? ?? inputGainDb).toInt();
    limiter = gain?['limiter'] as bool? ?? false;
    gainRestore = gain?['restore'] as bool? ?? false;
    await refreshSessions();
    notifyListeners();
    await _call('prepare', {'model': model.name});
  }

  void _applyProfiles(Map<Object?, Object?>? m) {
    if (m == null) return;
    selectedProfileId = m['selectedId'] as String?;
    profiles = [
      for (final p in m['profiles']! as List)
        VoiceProfile.fromMap(p as Map<Object?, Object?>),
    ];
  }

  Future<void> refreshSessions() async {
    final list =
        await _channel.invokeListMethod<Object?>('listSessions') ?? const [];
    sessions = [
      for (final s in list) SavedSession.fromMap(s! as Map<Object?, Object?>),
    ];
    notifyListeners();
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
        if (next == EngineState.recording || next == EngineState.demo)
          live = LiveView();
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
        unawaited(refreshSessions());
        listeningToSeparated = true;
        position = 0;
      case 'segmentProbe':
        final r = result;
        if (r != null && r.sessionId == e['sessionId']) {
          r.segmentProbe = ProbeReport.tryParse(e['data']);
          r.segmentProbePending = false;
        }
      case 'error':
        error = e['message'] as String?;
      case 'separationWarning':
        warning = e['message'] as String?;
      case 'profiles':
        _applyProfiles(e);
      case 'filePlayback':
        final path = e['path'] as String?;
        if (e['playing'] == true) {
          playingFile = path;
        } else if (playingFile == path) {
          playingFile = null;
        }
    }
    notifyListeners();
  }

  void _restartTicker() {
    _ticker?.cancel();
    _ticker = null;
    elapsed = 0;
    // Chỉ đếm giây; đăng ký tự dừng ở phía Kotlin khi đủ thời gian ghi âm.
    if (state != EngineState.enrolling && state != EngineState.recording) {
      return;
    }
    _ticker = Timer.periodic(const Duration(seconds: 1), (_) {
      elapsed++;
      notifyListeners();
      if (elapsed >= maxTakeSeconds && state == EngineState.recording) {
        unawaited(finishTake());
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
      _setError(
        'Cần quyền micro để thu âm. Bật quyền này trong phần cài đặt của app.',
      );
    }
  }

  void _markStopped() {
    playing = false;
    position = 0;
  }

  Future<void> selectProfile(String id) => _call('selectProfile', {'id': id});

  Future<void> deleteProfile(String id) => _call('deleteProfile', {'id': id});

  /// Mở lại một phiên đã lưu để nghe A/B và xem lại kết quả.
  Future<void> openSession(String id) {
    _markStopped();
    return _call('loadSession', {'id': id});
  }

  /// Tách lại âm thanh gốc của một phiên với mẫu giọng đang chọn (tạo phiên mới).
  Future<void> replaySession(String id) {
    _markStopped();
    warning = null;
    return _call('replaySession', {'id': id, 'model': model.name});
  }

  Future<void> deleteSession(String id) async {
    await _call('deleteSession', {'id': id});
    await refreshSessions();
  }

  /// Nghe / dừng một tệp đã lưu.
  Future<void> toggleFile(String path) async {
    if (playingFile == path) {
      await _call('stopFile');
    } else {
      _markStopped();
      await _call('playFile', {'path': path});
    }
  }

  Future<List<AudioFile>> audioFiles() async {
    final list =
        await _channel.invokeListMethod<Object?>('audioFiles') ?? const [];
    return [
      for (final f in list) AudioFile.fromMap(f! as Map<Object?, Object?>),
    ];
  }

  /// Gửi tệp qua ứng dụng khác; [wholeSession] gửi cả bản gốc, bản đã tách và meta.json của phiên.
  Future<void> shareFile(String path, {bool wholeSession = false}) =>
      _call('shareFile', {'path': path, 'wholeSession': wholeSession});

  Future<void> openFile(String path) => _call('openFile', {'path': path});

  /// Bật/tắt bộ lọc; áp dụng từ lần tách hoặc trò chuyện kế tiếp.
  /// Đổi khuếch đại / limiter. Kéo thanh trượt thì chỉ đổi số trên màn hình; [save] khi thả tay.
  Future<void> setInputGain({
    bool? on,
    int? db,
    bool? limiter,
    bool? restore,
    bool save = true,
  }) async {
    inputGain = on ?? inputGain;
    inputGainDb = db ?? inputGainDb;
    this.limiter = limiter ?? this.limiter;
    gainRestore = restore ?? gainRestore;
    notifyListeners();
    if (!save) return;
    await _call('setInputGain', {
      'on': inputGain,
      'db': inputGainDb,
      'limiter': this.limiter,
      'restore': gainRestore,
    });
  }

  Future<void> setFilters({bool? highPass, bool? rnnoise}) async {
    this.highPass = highPass ?? this.highPass;
    this.rnnoise = rnnoise ?? this.rnnoise;
    notifyListeners();
    await _call('setFilters', {
      'highPass': this.highPass,
      'rnnoise': this.rnnoise,
    });
  }

  Future<void> setLeakGate(bool value) async {
    leakGate = value;
    notifyListeners();
    await _call('setLeakGate', {'on': value});
  }

  /// Đang phát đúng đoạn [from]–[to] của bản gốc ([original]) hay bản đã tách.
  bool isPlayingClip(int from, int to, {bool original = false}) =>
      clipPath != null &&
      playingFile == clipPath &&
      clipPath!.endsWith('clip_${original ? 'o_' : ''}${from}_$to.wav');

  /// Nghe / dừng riêng một đoạn của bản gốc hoặc bản đã tách đang mở.
  Future<void> toggleRange(int from, int to, {bool original = false}) async {
    if (clipPath != null && playingFile == clipPath) {
      final same = isPlayingClip(from, to, original: original);
      await _call('stopFile');
      if (same) return;
    }
    _markStopped();
    try {
      clipPath = await _channel.invokeMethod<String>('playClip', {
        'from': from,
        'to': to,
        'original': original,
      });
    } on PlatformException catch (e) {
      _setError(e.message ?? e.code);
    }
    notifyListeners();
  }

  /// Nghe / dừng riêng một câu của bản đã tách đang mở.
  Future<void> toggleClip(UtteranceCheck u) async {
    if (clipPath != null && playingFile == clipPath) {
      await _call('stopFile');
      return;
    }
    _markStopped();
    try {
      clipPath = await _channel.invokeMethod<String>('playClip', {
        'from': u.from,
        'to': u.to,
      });
    } on PlatformException catch (e) {
      _setError(e.message ?? e.code);
    }
    notifyListeners();
  }

  /// Lưu đáp án cho phiên [id] (rỗng thì xóa). Nếu phiên đó đang mở thì cập nhật luôn phần so sánh.
  Future<void> setAnswer(String id, String text) async {
    await _call('setAnswer', {'id': id, 'text': text});
    final open = result;
    if (error == null && open != null && open.sessionId == id) {
      open.answer = text.trim().isEmpty ? null : text.trim();
    }
    notifyListeners();
    await refreshSessions();
  }

  Future<void> renameSession(String id, String name) async {
    await _call('renameSession', {'id': id, 'name': name});
    await refreshSessions();
  }

  void setDemoVoice(String value) {
    demoVoice = value;
    notifyListeners();
  }

  Future<void> forgetVoice() => _call('forgetVoice');

  /// Chạy thử tách giọng trên một file âm thanh chọn từ máy (chế độ nhà phát triển).
  Future<void> runFile() async {
    final picked = await pickAudioFile();
    if (picked == null) return;
    _markStopped();
    warning = null;
    await _call('runFile', {'uri': picked.uri, 'model': model.name});
  }

  Future<void> startTake() {
    warning = null;
    return _startTake();
  }

  Future<void> _startTake() => _withMicrophone(
    () => _call('startTake', {'model': model.name, 'listen': listenLive}),
  );

  Future<void> finishTake() => _call('finishTake');

  Future<void> runDemo() {
    _markStopped();
    warning = null;
    return _call('runDemo', {
      'model': model.name,
      'listen': listenLive,
      'voice': demoVoice,
    });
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
