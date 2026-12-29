import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'learning.dart';
import 'save_sheet.dart';

/// Kho học tập: từ cần học, từ đã học, câu cần học.
class LearningPage extends StatefulWidget {
  const LearningPage({super.key, required this.learning});

  final LearningController learning;

  @override
  State<LearningPage> createState() => _LearningPageState();
}

class _LearningPageState extends State<LearningPage> {
  final _search = TextEditingController();
  String _query = '';

  @override
  void initState() {
    super.initState();
    unawaited(widget.learning.load());
  }

  @override
  void dispose() {
    _search.dispose();
    super.dispose();
  }

  bool _matchWord(LearningWord w) {
    if (_query.isEmpty) return true;
    final q = _query.toLowerCase();
    return w.text.toLowerCase().contains(q) ||
        w.meanings.any(
          (m) => '${m.meaning} ${m.example} ${m.exampleVi}'
              .toLowerCase()
              .contains(q),
        );
  }

  bool _matchSentence(LearningSentence s) =>
      _query.isEmpty ||
      '${s.text} ${s.translation}'.toLowerCase().contains(_query.toLowerCase());

  @override
  Widget build(BuildContext context) {
    final learning = widget.learning;
    return DefaultTabController(
      length: 3,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('Kho học tập'),
          actions: [
            IconButton(
              tooltip: 'Cài đặt Kho học tập',
              icon: const Icon(Icons.tune),
              onPressed: () => showDialog<void>(
                context: context,
                builder: (_) => _SettingsDialog(learning: learning),
              ),
            ),
          ],
          bottom: PreferredSize(
            preferredSize: const Size.fromHeight(112),
            child: ListenableBuilder(
              listenable: learning,
              builder: (context, _) => Column(
                children: [
                  Padding(
                    padding: const EdgeInsets.fromLTRB(16, 0, 16, 4),
                    child: TextField(
                      controller: _search,
                      decoration: const InputDecoration(
                        prefixIcon: Icon(Icons.search),
                        hintText: 'Tìm từ, nghĩa hoặc câu',
                        isDense: true,
                        border: OutlineInputBorder(),
                      ),
                      onChanged: (v) => setState(() => _query = v.trim()),
                    ),
                  ),
                  TabBar(
                    tabs: [
                      Tab(text: 'Từ cần học (${learning.learning.length})'),
                      Tab(text: 'Đã học (${learning.learned.length})'),
                      Tab(text: 'Câu (${learning.sentences.length})'),
                    ],
                  ),
                ],
              ),
            ),
          ),
        ),
        body: ListenableBuilder(
          listenable: learning,
          builder: (context, _) => TabBarView(
            children: [
              _WordList(
                learning: learning,
                words: learning.learning.where(_matchWord).toList(),
              ),
              _WordList(
                learning: learning,
                words: learning.learned.where(_matchWord).toList(),
              ),
              _SentenceList(
                learning: learning,
                sentences: learning.sentences.where(_matchSentence).toList(),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// Ngôn ngữ để phát âm; dữ liệu cũ chưa có mã ngôn ngữ thì đọc bằng tiếng Anh.
String _lang(String language) => language.isEmpty ? 'en' : language;

void _snack(BuildContext context, String? message) {
  if (message == null || !context.mounted) return;
  ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
}

Future<bool> _confirm(BuildContext context, String message) async =>
    await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        content: Text(message),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Hủy'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Xóa'),
          ),
        ],
      ),
    ) ??
    false;

class _WordList extends StatelessWidget {
  const _WordList({required this.learning, required this.words});

  final LearningController learning;
  final List<LearningWord> words;

  @override
  Widget build(BuildContext context) {
    if (words.isEmpty) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(32),
          child: Text(
            'Chưa có từ nào. Nhấn giữ một tin nhắn của AI để lưu từ, hoặc nói "lưu từ … vào danh sách cần học".',
            textAlign: TextAlign.center,
          ),
        ),
      );
    }
    return ListView.builder(
      itemCount: words.length,
      itemBuilder: (context, i) =>
          _WordTile(learning: learning, word: words[i]),
    );
  }
}

class _WordTile extends StatelessWidget {
  const _WordTile({required this.learning, required this.word});

  final LearningController learning;
  final LearningWord word;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final w = word;
    return ExpansionTile(
      title: Row(
        children: [
          Expanded(child: Text(w.text, style: theme.textTheme.titleMedium)),
          if (!w.learned)
            Tooltip(
              message:
                  'AI đã dùng từ này trong ${w.uses} câu trả lời, cần ${w.target}',
              child: Chip(
                label: Text(w.progress),
                visualDensity: VisualDensity.compact,
              ),
            ),
        ],
      ),
      subtitle: Text(
        w.meanings.isEmpty
            ? '(chưa có nghĩa)'
            : w.meanings
                  .map((m) => m.meaning)
                  .where((m) => m.isNotEmpty)
                  .join(' · '),
        maxLines: 2,
        overflow: TextOverflow.ellipsis,
      ),
      leading: IconButton(
        tooltip: 'Phát âm "${w.text}"',
        icon: const Icon(Icons.volume_up),
        onPressed: () => learning.speak(w.text, language: _lang(w.language)),
      ),
      childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
      expandedCrossAxisAlignment: CrossAxisAlignment.start,
      children: [
        for (final m in w.meanings)
          Padding(
            padding: const EdgeInsets.only(bottom: 10),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        m.meaning.isEmpty ? '(chưa có nghĩa)' : m.meaning,
                        style: theme.textTheme.bodyLarge,
                      ),
                      if (m.example.isNotEmpty)
                        Text(
                          m.example,
                          style: theme.textTheme.bodyMedium?.copyWith(
                            fontStyle: FontStyle.italic,
                          ),
                        ),
                      if (m.exampleVi.isNotEmpty)
                        Text(
                          m.exampleVi,
                          style: theme.textTheme.bodySmall?.copyWith(
                            color: theme.colorScheme.onSurfaceVariant,
                          ),
                        ),
                    ],
                  ),
                ),
                if (m.example.isNotEmpty)
                  IconButton(
                    tooltip: 'Phát âm câu ví dụ',
                    icon: const Icon(Icons.record_voice_over_outlined),
                    onPressed: () =>
                        learning.speak(m.example, language: _lang(w.language)),
                  ),
              ],
            ),
          ),
        Wrap(
          spacing: 8,
          children: [
            TextButton.icon(
              icon: const Icon(Icons.edit_outlined),
              label: const Text('Sửa'),
              onPressed: () => showDialog<void>(
                context: context,
                builder: (_) => _WordEditor(learning: learning, word: w),
              ),
            ),
            TextButton.icon(
              icon: Icon(w.learned ? Icons.replay : Icons.check_circle_outline),
              label: Text(w.learned ? 'Học lại' : 'Đánh dấu đã học'),
              onPressed: () async => _snack(
                context,
                await learning.setLearned(w.id, learned: !w.learned),
              ),
            ),
            TextButton.icon(
              icon: const Icon(Icons.delete_outline),
              label: const Text('Xóa'),
              onPressed: () async {
                if (await _confirm(
                  context,
                  'Xóa từ "${w.text}" và mọi nghĩa của nó?',
                )) {
                  if (context.mounted)
                    _snack(context, await learning.deleteWord(w.id));
                }
              },
            ),
          ],
        ),
      ],
    );
  }
}

/// Sửa chữ của từ và các nghĩa (thêm, sửa, xóa nghĩa).
class _WordEditor extends StatefulWidget {
  const _WordEditor({required this.learning, required this.word});

  final LearningController learning;
  final LearningWord word;

  @override
  State<_WordEditor> createState() => _WordEditorState();
}

class _WordEditorState extends State<_WordEditor> {
  late final _text = TextEditingController(text: widget.word.text);
  late final List<List<TextEditingController>> _meanings = [
    for (final m in widget.word.meanings)
      [
        TextEditingController(text: m.meaning),
        TextEditingController(text: m.example),
        TextEditingController(text: m.exampleVi),
      ],
  ];
  String? _error;

  @override
  void dispose() {
    _text.dispose();
    for (final row in _meanings) {
      for (final c in row) {
        c.dispose();
      }
    }
    super.dispose();
  }

  Future<void> _save() async {
    final error = await widget.learning.updateWord(widget.word.id, _text.text, [
      for (final row in _meanings)
        LearningMeaning(row[0].text, row[1].text, row[2].text),
    ]);
    if (!mounted) return;
    if (error == null) {
      Navigator.pop(context);
    } else {
      setState(() => _error = error);
    }
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Sửa từ'),
      content: SizedBox(
        width: double.maxFinite,
        child: ListView(
          shrinkWrap: true,
          children: [
            TextField(
              controller: _text,
              decoration: const InputDecoration(labelText: 'Từ'),
            ),
            for (var i = 0; i < _meanings.length; i++) ...[
              const Divider(height: 24),
              Row(
                children: [
                  Expanded(child: Text('Nghĩa ${i + 1}')),
                  IconButton(
                    tooltip: 'Xóa nghĩa ${i + 1}',
                    icon: const Icon(Icons.remove_circle_outline),
                    onPressed: () => setState(() => _meanings.removeAt(i)),
                  ),
                ],
              ),
              TextField(
                controller: _meanings[i][0],
                decoration: const InputDecoration(
                  labelText: 'Nghĩa tiếng Việt',
                ),
              ),
              TextField(
                controller: _meanings[i][1],
                decoration: const InputDecoration(labelText: 'Câu ví dụ'),
              ),
              TextField(
                controller: _meanings[i][2],
                decoration: const InputDecoration(labelText: 'Nghĩa câu ví dụ'),
              ),
            ],
            TextButton.icon(
              icon: const Icon(Icons.add),
              label: const Text('Thêm nghĩa'),
              onPressed: () => setState(
                () => _meanings.add([
                  TextEditingController(),
                  TextEditingController(),
                  TextEditingController(),
                ]),
              ),
            ),
            if (_error case final e?)
              Text(
                e,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(onPressed: _save, child: const Text('Lưu')),
      ],
    );
  }
}

class _SentenceList extends StatelessWidget {
  const _SentenceList({required this.learning, required this.sentences});

  final LearningController learning;
  final List<LearningSentence> sentences;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    if (sentences.isEmpty) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(32),
          child: Text(
            'Chưa có câu nào. Nhấn giữ một tin nhắn của AI để lưu câu, hoặc nói "thêm câu vừa rồi vào kho học tập".',
            textAlign: TextAlign.center,
          ),
        ),
      );
    }
    return ListView.builder(
      itemCount: sentences.length,
      itemBuilder: (context, i) {
        final s = sentences[i];
        return ListTile(
          title: Text(s.text),
          subtitle: s.translation.isEmpty ? null : Text(s.translation),
          leading: IconButton(
            tooltip: 'Phát âm câu',
            icon: const Icon(Icons.volume_up),
            onPressed: () =>
                learning.speak(s.text, language: _lang(s.language)),
          ),
          onTap: () => showSaveSheet(context, learning, s.text),
          trailing: PopupMenuButton<String>(
            tooltip: 'Thao tác với câu',
            onSelected: (action) async {
              switch (action) {
                case 'words':
                  await showSaveSheet(context, learning, s.text);
                case 'edit':
                  await showDialog<void>(
                    context: context,
                    builder: (_) =>
                        _SentenceEditor(learning: learning, sentence: s),
                  );
                case 'context':
                  await showDialog<void>(
                    context: context,
                    builder: (context) => AlertDialog(
                      title: const Text('Ngữ cảnh'),
                      content: Text(
                        s.context.isEmpty ? '(không có)' : s.context,
                      ),
                      actions: [
                        TextButton(
                          onPressed: () => Navigator.pop(context),
                          child: const Text('Đóng'),
                        ),
                      ],
                    ),
                  );
                default:
                  if (await _confirm(context, 'Xóa câu "${s.text}"?') &&
                      context.mounted) {
                    _snack(context, await learning.deleteSentence(s.id));
                  }
              }
            },
            itemBuilder: (_) => [
              const PopupMenuItem(
                value: 'words',
                child: Text('Chọn từ để học'),
              ),
              const PopupMenuItem(value: 'edit', child: Text('Sửa')),
              const PopupMenuItem(
                value: 'context',
                child: Text('Xem ngữ cảnh'),
              ),
              PopupMenuItem(
                value: 'delete',
                child: Text(
                  'Xóa',
                  style: TextStyle(color: theme.colorScheme.error),
                ),
              ),
            ],
          ),
        );
      },
    );
  }
}

class _SentenceEditor extends StatefulWidget {
  const _SentenceEditor({required this.learning, required this.sentence});

  final LearningController learning;
  final LearningSentence sentence;

  @override
  State<_SentenceEditor> createState() => _SentenceEditorState();
}

class _SentenceEditorState extends State<_SentenceEditor> {
  late final _text = TextEditingController(text: widget.sentence.text);
  late final _translation = TextEditingController(
    text: widget.sentence.translation,
  );
  String? _error;

  @override
  void dispose() {
    _text.dispose();
    _translation.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Sửa câu'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          TextField(
            controller: _text,
            maxLines: null,
            decoration: const InputDecoration(labelText: 'Câu'),
          ),
          TextField(
            controller: _translation,
            maxLines: null,
            decoration: const InputDecoration(labelText: 'Nghĩa tiếng Việt'),
          ),
          if (_error case final e?)
            Text(
              e,
              style: TextStyle(color: Theme.of(context).colorScheme.error),
            ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () async {
            final error = await widget.learning.updateSentence(
              widget.sentence.id,
              _text.text,
              _translation.text,
            );
            if (!context.mounted) return;
            if (error == null) {
              Navigator.pop(context);
            } else {
              setState(() => _error = error);
            }
          },
          child: const Text('Lưu'),
        ),
      ],
    );
  }
}

/// Cài đặt: số từ chọn ngẫu nhiên mỗi lượt, số câu trả lời để coi là đã học.
class _SettingsDialog extends StatefulWidget {
  const _SettingsDialog({required this.learning});

  final LearningController learning;

  @override
  State<_SettingsDialog> createState() => _SettingsDialogState();
}

class _SettingsDialogState extends State<_SettingsDialog> {
  late int _perReply = widget.learning.wordsPerReply;
  late int _toLearn = widget.learning.usesToLearn;

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Cài đặt Kho học tập'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('Số từ đang học AI thử dùng mỗi lượt: $_perReply'),
          Slider(
            value: _perReply.toDouble(),
            max: 10,
            divisions: 10,
            label: '$_perReply',
            onChanged: (v) => setState(() => _perReply = v.round()),
          ),
          Text('Số câu trả lời có từ để coi là đã học: $_toLearn'),
          Slider(
            value: _toLearn.toDouble(),
            min: 1,
            max: 20,
            divisions: 19,
            label: '$_toLearn',
            onChanged: (v) => setState(() => _toLearn = v.round()),
          ),
          Text(
            'Mỗi câu trả lời chỉ tính tối đa 1 lần cho mỗi từ, và chỉ khi từ thật sự có trong câu.',
            style: Theme.of(context).textTheme.bodySmall,
          ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('Hủy'),
        ),
        FilledButton(
          onPressed: () async {
            await widget.learning.saveSettings(
              wordsPerReply: _perReply,
              usesToLearn: _toLearn,
            );
            if (context.mounted) Navigator.pop(context);
          },
          child: const Text('Lưu'),
        ),
      ],
    );
  }
}
