import 'package:material_ui/material_ui.dart';

import 'learning.dart';

/// Bảng lưu từ một tin nhắn AI: tích chọn câu để lưu, chạm vào từ để lưu từ đó (kèm câu gốc).
Future<void> showSaveSheet(
  BuildContext context,
  LearningController learning,
  String text,
) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (_) => _SaveSheet(learning: learning, text: text),
  );
}

class _SaveSheet extends StatefulWidget {
  const _SaveSheet({required this.learning, required this.text});

  final LearningController learning;
  final String text;

  @override
  State<_SaveSheet> createState() => _SaveSheetState();
}

class _SaveSheetState extends State<_SaveSheet> {
  late final List<String> _sentences = splitSentences(widget.text);

  /// Từ của từng câu, tách bằng ICU (tiếng viết liền cũng tách được); chưa xong thì tạm tách theo dấu cách.
  final Map<int, List<String>> _words = {};

  @override
  void initState() {
    super.initState();
    for (var i = 0; i < _sentences.length; i++) {
      widget.learning.segment(_sentences[i]).then((words) {
        if (mounted) setState(() => _words[i] = words);
      });
    }
  }

  late final Set<int> _picked = {for (var i = 0; i < _sentences.length; i++) i};
  final Set<String> _savingWords = {};
  bool _saving = false;
  String? _status;

  Future<void> _saveSentences(List<String> list) async {
    setState(() => _saving = true);
    final message = await widget.learning.addSentences(list, widget.text);
    if (mounted)
      setState(() {
        _saving = false;
        _status = message;
      });
  }

  Future<void> _saveWord(String word, String sentence) async {
    setState(() => _savingWords.add('$word|$sentence'));
    final message = await widget.learning.addWord(word, sentence);
    if (mounted)
      setState(() {
        _savingWords.remove('$word|$sentence');
        _status = message;
      });
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return SafeArea(
      child: Padding(
        padding: EdgeInsets.fromLTRB(
          20,
          0,
          20,
          16 + MediaQuery.viewInsetsOf(context).bottom,
        ),
        child: ConstrainedBox(
          constraints: BoxConstraints(
            maxHeight: MediaQuery.sizeOf(context).height * 0.75,
          ),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text('Lưu vào Kho học tập', style: theme.textTheme.titleLarge),
              const SizedBox(height: 4),
              Text(
                'Tích câu muốn lưu. Chạm vào một từ để lưu từ đó, hoặc bôi đen một đoạn rồi chọn "Lưu vào Từ cần học" (dùng cho tiếng Nhật, Trung...). App tự tra nghĩa theo câu.',
                style: theme.textTheme.bodySmall,
              ),
              const SizedBox(height: 8),
              Flexible(
                child: ListView(
                  shrinkWrap: true,
                  children: [
                    for (var i = 0; i < _sentences.length; i++)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 6),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            CheckboxListTile(
                              contentPadding: EdgeInsets.zero,
                              controlAffinity: ListTileControlAffinity.leading,
                              value: _picked.contains(i),
                              onChanged: (v) => setState(
                                () => v! ? _picked.add(i) : _picked.remove(i),
                              ),
                              // Bôi đen một đoạn để lưu: dùng được cho mọi thứ tiếng, kể cả tiếng viết liền (Nhật, Trung, Thái).
                              title: SelectableText(
                                _sentences[i],
                                contextMenuBuilder: (context, state) {
                                  final selected = state
                                      .textEditingValue
                                      .selection
                                      .textInside(state.textEditingValue.text)
                                      .trim();
                                  return AdaptiveTextSelectionToolbar.buttonItems(
                                    anchors: state.contextMenuAnchors,
                                    buttonItems: [
                                      if (selected.isNotEmpty)
                                        ContextMenuButtonItem(
                                          label: 'Lưu vào Từ cần học',
                                          onPressed: () {
                                            state.hideToolbar();
                                            _saveWord(selected, _sentences[i]);
                                          },
                                        ),
                                      ...state.contextMenuButtonItems,
                                    ],
                                  );
                                },
                              ),
                            ),
                            Wrap(
                              spacing: 6,
                              runSpacing: 4,
                              children: [
                                for (final w
                                    in _words[i] ?? wordsOf(_sentences[i]))
                                  ActionChip(
                                    label: Text(w),
                                    tooltip: 'Lưu từ "$w"',
                                    avatar:
                                        _savingWords.contains(
                                          '$w|${_sentences[i]}',
                                        )
                                        ? const SizedBox.square(
                                            dimension: 14,
                                            child: CircularProgressIndicator(
                                              strokeWidth: 2,
                                            ),
                                          )
                                        : null,
                                    onPressed: () =>
                                        _saveWord(w, _sentences[i]),
                                  ),
                              ],
                            ),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
              if (_status case final s?) ...[
                const SizedBox(height: 8),
                Text(s, style: TextStyle(color: theme.colorScheme.primary)),
              ],
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton(
                      onPressed: _saving
                          ? null
                          : () => _saveSentences([widget.text]),
                      child: const Text('Lưu cả câu trả lời'),
                    ),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: FilledButton(
                      onPressed: _saving || _picked.isEmpty
                          ? null
                          : () => _saveSentences([
                              for (final i in _picked.toList()..sort())
                                _sentences[i],
                            ]),
                      child: Text(
                        _saving
                            ? 'Đang lưu…'
                            : 'Lưu ${_picked.length} câu đã chọn',
                      ),
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}
