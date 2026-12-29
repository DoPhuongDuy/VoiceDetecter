import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../separation/voice_engine.dart';

/// Một nghĩa của từ, kèm câu ví dụ.
class LearningMeaning {
  LearningMeaning.fromMap(Map<Object?, Object?> m)
    : meaning = m['meaning'] as String? ?? '',
      example = m['example'] as String? ?? '',
      exampleVi = m['exampleVi'] as String? ?? '';

  LearningMeaning(this.meaning, this.example, this.exampleVi);

  final String meaning;
  final String example;
  final String exampleVi;

  Map<String, Object?> toMap() => {
    'meaning': meaning,
    'example': example,
    'exampleVi': exampleVi,
  };
}

/// Một từ trong Kho học tập (mỗi từ một bản ghi, có thể nhiều nghĩa).
class LearningWord {
  LearningWord.fromMap(Map<Object?, Object?> m)
    : id = (m['id']! as num).toInt(),
      text = m['text']! as String,
      learned = m['status'] == 'learned',
      uses = (m['uses'] as num? ?? 0).toInt(),
      target = (m['target'] as num? ?? 3).toInt(),
      language = m['language'] as String? ?? '',
      createdAt = DateTime.fromMillisecondsSinceEpoch(
        (m['createdAt'] as num? ?? 0).toInt(),
      ),
      meanings = [
        for (final x in (m['meanings'] as List?) ?? const [])
          LearningMeaning.fromMap(x as Map<Object?, Object?>),
      ];

  final int id;
  final String text;
  final bool learned;

  /// Số câu trả lời AI khác nhau đã dùng từ này / số cần để coi là đã học.
  final int uses;
  final int target;
  final DateTime createdAt;
  final List<LearningMeaning> meanings;

  /// Mã ngôn ngữ BCP-47 (en, ja, fr...); rỗng nếu chưa biết.
  final String language;

  String get progress => '$uses/$target';
}

/// Một câu cần học.
class LearningSentence {
  LearningSentence.fromMap(Map<Object?, Object?> m)
    : id = (m['id']! as num).toInt(),
      text = m['text']! as String,
      translation = m['translation'] as String? ?? '',
      context = m['context'] as String? ?? '',
      language = m['language'] as String? ?? '',
      createdAt = DateTime.fromMillisecondsSinceEpoch(
        (m['createdAt'] as num? ?? 0).toInt(),
      );

  final int id;
  final String text;
  final String translation;

  /// Câu trả lời đầy đủ của AI chứa câu này.
  final String context;

  /// Mã ngôn ngữ BCP-47 của câu.
  final String language;
  final DateTime createdAt;
}

/// Tách câu trả lời thành từng câu (giống phía Kotlin).
List<String> splitSentences(String text) => text
    .split(RegExp(r'(?<=[.!?…])\s+|(?<=[。！？])\s*'))
    .map((s) => s.trim())
    .where((s) => s.isNotEmpty)
    .toList();

/// Các từ trong một câu, bỏ dấu câu ở hai đầu.
List<String> wordsOf(String sentence) => sentence
    .split(RegExp(r'\s+'))
    .map(
      (w) => w.replaceAll(
        RegExp(r"^[^\p{L}\p{N}]+|[^\p{L}\p{N}]+$", unicode: true),
        '',
      ),
    )
    .where((w) => w.isNotEmpty)
    .toList();

/// Trạng thái Kho học tập cho giao diện; dữ liệu thật nằm phía Kotlin (lưu trên máy).
class LearningController extends ChangeNotifier {
  LearningController() {
    _events = voiceEvents.listen((event) {
      final e = event! as Map<Object?, Object?>;
      if (e['type'] == 'learningChanged') unawaited(load());
    });
    unawaited(load());
  }

  static const _channel = MethodChannel('voice_extractor');
  late final StreamSubscription<Object?> _events;

  List<LearningWord> words = const [];
  List<LearningSentence> sentences = const [];
  int wordsPerReply = 2;
  int usesToLearn = 3;

  List<LearningWord> get learning => words.where((w) => !w.learned).toList();
  List<LearningWord> get learned => words.where((w) => w.learned).toList();

  Future<void> load() async {
    final m = await _channel.invokeMapMethod<String, Object?>(
      'learningSnapshot',
    );
    if (m == null) return;
    final settings = m['settings'] as Map?;
    wordsPerReply = (settings?['wordsPerReply'] as num? ?? 2).toInt();
    usesToLearn = (settings?['usesToLearn'] as num? ?? 3).toInt();
    words = [
      for (final w in m['words']! as List)
        LearningWord.fromMap(w as Map<Object?, Object?>),
    ];
    sentences = [
      for (final s in m['sentences']! as List)
        LearningSentence.fromMap(s as Map<Object?, Object?>),
    ];
    notifyListeners();
  }

  /// Lưu một từ chọn trong [sentence]. Trả về câu thông báo kết quả cho người dùng.
  Future<String> addWord(String word, String sentence) async {
    try {
      final r = await _channel.invokeMapMethod<String, Object?>(
        'learningAddWord',
        {'word': word, 'sentence': sentence},
      );
      final w = r?['word'] ?? word;
      return switch (r?['outcome']) {
        'added' => 'Đã lưu "$w" vào Từ cần học',
        'new_meaning' => '"$w" đã có, đã thêm nghĩa mới',
        'exists_learned' => '"$w" đã nằm trong Từ đã học',
        _ => '"$w" đã có trong Từ cần học',
      };
    } on PlatformException catch (e) {
      return e.message ?? 'Không lưu được từ';
    }
  }

  /// Lưu các câu; câu đã có thì bỏ qua.
  Future<String> addSentences(List<String> list, String context) async {
    try {
      final r = await _channel.invokeMapMethod<String, Object?>(
        'learningAddSentences',
        {'sentences': list, 'context': context},
      );
      final added = r?['added'] ?? 0, existed = r?['existed'] ?? 0;
      return [
        if (added != 0) 'Đã lưu $added câu vào Câu cần học',
        if (existed != 0) '$existed câu đã có sẵn',
      ].join(', ');
    } on PlatformException catch (e) {
      return e.message ?? 'Không lưu được câu';
    }
  }

  Future<String?> _call(String method, Map<String, Object?> args) async {
    try {
      await _channel.invokeMethod<void>(method, args);
      return null;
    } on PlatformException catch (e) {
      return e.message ?? e.code;
    }
  }

  Future<String?> updateWord(
    int id,
    String text,
    List<LearningMeaning> meanings,
  ) => _call('learningUpdateWord', {
    'id': id,
    'text': text,
    'meanings': [for (final m in meanings) m.toMap()],
  });

  Future<String?> deleteWord(int id) => _call('learningDeleteWord', {'id': id});

  Future<String?> setLearned(int id, {required bool learned}) =>
      _call('learningSetStatus', {'id': id, 'learned': learned});

  Future<String?> updateSentence(int id, String text, String translation) =>
      _call('learningUpdateSentence', {
        'id': id,
        'text': text,
        'translation': translation,
      });

  Future<String?> deleteSentence(int id) =>
      _call('learningDeleteSentence', {'id': id});

  Future<String?> saveSettings({
    required int wordsPerReply,
    required int usesToLearn,
  }) => _call('learningSetSettings', {
    'wordsPerReply': wordsPerReply,
    'usesToLearn': usesToLearn,
  });

  /// Tách câu thành từng từ bằng bộ tách từ ICU của Android (tách được cả tiếng Nhật, Trung, Thái).
  Future<List<String>> segment(String text) async {
    try {
      return await _channel.invokeListMethod<String>('segmentWords', {
            'text': text,
          }) ??
          wordsOf(text);
    } on PlatformException {
      return wordsOf(text);
    }
  }

  /// Phát âm bằng giọng đọc của máy.
  Future<String?> speak(String text, {String language = 'en'}) =>
      _call('speakText', {'text': text, 'language': language});

  @override
  void dispose() {
    unawaited(_events.cancel());
    super.dispose();
  }
}
