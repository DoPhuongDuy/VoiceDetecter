import 'package:material_ui/material_ui.dart';

import '../storage/score_view.dart';
import '../storage/transcript_compare.dart';
import 'enroll.dart';

/// Đổi thành false để ẩn hẳn phần Debug khỏi màn hình đăng ký.
const showEnrollDebug = true;

/// Debug: VAD + STT trên bản gốc và bản sau xử lý. Chỉ chạy khi bấm nút, không ảnh hưởng chất lượng hay việc lưu.
class EnrollDebugSection extends StatelessWidget {
  const EnrollDebugSection({
    required this.controller,
    required this.draft,
    required this.busy,
    super.key,
  });

  final EnrollController controller;
  final EnrollDraft draft;
  final bool busy;

  Future<void> _edit(BuildContext context) async {
    final text = await showDialog<String>(
      context: context,
      builder: (_) => _AnswerDialog(initial: draft.answer ?? ''),
    );
    if (text != null) await controller.setAnswer(text);
  }

  static List<String> _words(TranscriptScore s, DiffKind kind) => [
    for (final t in s.tokens)
      if (t.kind == kind)
        switch (kind) {
          DiffKind.deleted => t.reference!,
          DiffKind.inserted => t.hypothesis!,
          _ => '${t.reference} → ${t.hypothesis}',
        },
  ];

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final small = theme.textTheme.bodySmall;
    final raw = draft.debugRaw;
    final processed = draft.debugProcessed;
    final answer = draft.answer;
    final change = raw == null || processed == null
        ? null
        : compareTranscript(raw.text, processed.text);
    final rawScore = answer == null || raw == null
        ? null
        : compareTranscript(answer, raw.text);
    final processedScore = answer == null || processed == null
        ? null
        : compareTranscript(answer, processed.text);
    final m = controller.debugMetrics;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text('Debug', style: theme.textTheme.titleMedium),
        const SizedBox(height: 4),
        Text(
          'Chép chữ bản gốc và bản sau xử lý để xem bộ xử lý có làm mất chữ không. '
          'Không dùng để chấm chất lượng.',
          style: small,
        ),
        const SizedBox(height: 8),
        OutlinedButton.icon(
          icon: const Icon(Icons.bug_report_outlined),
          label: Text(processed == null ? 'Chạy Debug' : 'Chạy lại Debug'),
          onPressed: busy || controller.configChanged
              ? null
              : controller.runDebug,
        ),
        if (raw != null) ...[
          const SizedBox(height: 12),
          _Branch('Chữ STT bản gốc', raw),
          if (processed != null)
            _Branch('Chữ STT bản sau xử lý', processed)
          else
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Text(
                'Cấu hình đã đổi nên chưa có chữ của bản sau xử lý. Bấm Chạy Debug.',
                style: small,
              ),
            ),
          if (change != null) ...[
            const SizedBox(height: 8),
            Text('Thay đổi so với bản gốc', style: theme.textTheme.labelLarge),
            if (change.errors == 0) Text('Không đổi chữ nào.', style: small),
            for (final (label, kind) in const [
              ('Thêm', DiffKind.inserted),
              ('Mất', DiffKind.deleted),
              ('Thay', DiffKind.substituted),
            ])
              if (_words(change, kind) case final words when words.isNotEmpty)
                Text(
                  '$label ${words.length}: ${words.join(', ')}',
                  style: small,
                ),
          ],
          if (m != null)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Text(
                [
                  'Lần Debug này ${(m.totalMs / 1000).toStringAsFixed(1)} giây',
                  if (m.loadedStt) 'gồm cả nạp model STT',
                  if (m.cpuPercent case final v?)
                    'CPU ${v.toStringAsFixed(0)}%',
                  if (m.ramMb case final v?) 'RAM ${v.toStringAsFixed(0)} MB',
                ].join(' · '),
                style: small,
              ),
            ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: Text(
                  draft.answerConfirmed
                      ? 'Đáp án (bạn đã xác nhận)'
                      : 'Đáp án tự động từ chữ STT gốc, chưa xác nhận',
                  style: theme.textTheme.labelLarge,
                ),
              ),
              TextButton.icon(
                icon: const Icon(Icons.edit_outlined, size: 18),
                label: const Text('Sửa'),
                onPressed: busy ? null : () => _edit(context),
              ),
            ],
          ),
          Text(answer ?? 'Chưa có chữ nào.'),
          if (answer != null && !draft.answerConfirmed)
            Align(
              alignment: Alignment.centerLeft,
              child: TextButton(
                onPressed: busy ? null : () => controller.setAnswer(answer),
                child: const Text('Đúng rồi, xác nhận'),
              ),
            ),
          if (rawScore != null) ScoreView('Bản gốc so với đáp án', rawScore),
          if (processedScore != null)
            ScoreView('Bản sau xử lý so với đáp án', processedScore),
        ],
      ],
    );
  }
}

class _Branch extends StatelessWidget {
  const _Branch(this.title, this.branch);

  final String title;
  final DebugBranch branch;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title, style: theme.textTheme.labelLarge),
          Text(branch.text.isEmpty ? '(không nghe ra chữ nào)' : branch.text),
          Text(
            '${branch.seconds.toStringAsFixed(1)} giây · ${branch.utterances} câu · '
            'VAD ${branch.vadMs.toStringAsFixed(0)} ms · STT ${branch.sttMs.toStringAsFixed(0)} ms',
            style: theme.textTheme.bodySmall,
          ),
        ],
      ),
    );
  }
}

class _AnswerDialog extends StatefulWidget {
  const _AnswerDialog({required this.initial});

  final String initial;

  @override
  State<_AnswerDialog> createState() => _AnswerDialogState();
}

class _AnswerDialogState extends State<_AnswerDialog> {
  late final _controller = TextEditingController(text: widget.initial);

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Đáp án của bản đăng ký'),
    content: TextField(
      controller: _controller,
      autofocus: true,
      minLines: 3,
      maxLines: 8,
      decoration: const InputDecoration(
        labelText: 'Chữ đúng bạn đã nói',
        helperText: 'Để trống thì dùng lại chữ STT gốc.',
        border: OutlineInputBorder(),
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('Hủy'),
      ),
      FilledButton(
        onPressed: () => Navigator.pop(context, _controller.text),
        child: const Text('Xác nhận'),
      ),
    ],
  );
}
