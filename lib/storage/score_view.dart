import 'package:material_ui/material_ui.dart';

import 'transcript_compare.dart';

/// Điểm WER/CER và các chỗ sai của một bản chữ so với đáp án.
class ScoreView extends StatelessWidget {
  const ScoreView(this.title, this.score, {super.key});

  final String title;
  final TranscriptScore score;

  static String _pct(double v) => '${(v * 100).toStringAsFixed(1)}%';

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final missing = [
      for (final t in score.tokens)
        if (t.kind == DiffKind.deleted) t.reference!,
    ];
    return Card(
      margin: const EdgeInsets.only(top: 8),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(title, style: theme.textTheme.labelLarge),
            const SizedBox(height: 4),
            Text(
              'WER ${_pct(score.wer)} · CER ${_pct(score.cer)} · '
              '${score.substitutions} từ sai, ${score.deletions} từ thiếu, ${score.insertions} từ thừa '
              '(đáp án ${score.referenceWords} từ)',
              style: theme.textTheme.bodySmall,
            ),
            const SizedBox(height: 6),
            // Chữ STT: từ đúng để bình thường, từ sai gạch dưới màu lỗi, từ thừa gạch ngang.
            Text.rich(
              TextSpan(
                children: [
                  for (final t in score.tokens)
                    if (t.kind != DiffKind.deleted)
                      TextSpan(
                        text: '${t.hypothesis} ',
                        style: switch (t.kind) {
                          DiffKind.substituted => TextStyle(
                            color: colors.error,
                            decoration: TextDecoration.underline,
                            fontWeight: FontWeight.bold,
                          ),
                          DiffKind.inserted => TextStyle(
                            color: colors.error,
                            decoration: TextDecoration.lineThrough,
                          ),
                          _ => null,
                        },
                      ),
                ],
              ),
              style: theme.textTheme.bodyLarge,
            ),
            if (score.tokens.any((t) => t.kind == DiffKind.substituted))
              Text(
                'Sai: ${[for (final t in score.tokens)
                  if (t.kind == DiffKind.substituted) '"${t.hypothesis}" → đúng là "${t.reference}"'].join(', ')}',
                style: theme.textTheme.bodySmall?.copyWith(color: colors.error),
              ),
            if (missing.isNotEmpty)
              Text(
                'Thiếu: ${missing.join(', ')}',
                style: theme.textTheme.bodySmall?.copyWith(color: colors.error),
              ),
          ],
        ),
      ),
    );
  }
}
