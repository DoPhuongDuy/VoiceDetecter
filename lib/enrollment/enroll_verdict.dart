import 'package:material_ui/material_ui.dart';

import 'enroll.dart';
import 'enroll_note.dart';

/// Trang kết quả khi tắt chế độ nhà phát triển: chỉ nhận xét mẫu tốt hay không và nên làm gì.
/// Không có bảng số đo, nút nghe, thời gian xử lý hay Debug (những thứ đó ở trang chi tiết).
class EnrollVerdictView extends StatelessWidget {
  const EnrollVerdictView({
    required this.controller,
    required this.draft,
    required this.busy,
    required this.retry,
    super.key,
  });

  final EnrollController controller;
  final EnrollDraft draft;
  final bool busy;

  /// Nút thu lại; null khi đang xem một mẫu đã lưu.
  final Widget? retry;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final verdict = draft.verdict;
    final color = levelColor(context, verdict.level);
    final changed = controller.configChanged;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const SizedBox(height: 16),
        Icon(levelIcon(verdict.level), size: 56, color: color),
        const SizedBox(height: 12),
        Text(
          verdict.title,
          textAlign: TextAlign.center,
          style: theme.textTheme.headlineSmall?.copyWith(color: color),
        ),
        const SizedBox(height: 24),
        if (draft.blockReason case final reason?)
          EnrollNote('Chưa lưu được: $reason', QualityLevel.bad),
        for (final n in verdict.notes) EnrollNote(n.text, n.level),
        const SizedBox(height: 16),
        if (changed) ...[
          const Text(
            'Cài đặt xử lý mẫu đang khác với kết quả này. Hãy xử lý lại trước khi lưu.',
          ),
          const SizedBox(height: 8),
          FilledButton.tonalIcon(
            icon: const Icon(Icons.refresh),
            label: const Text('Xử lý lại theo cài đặt hiện tại'),
            onPressed: busy ? null : controller.reprocess,
          ),
          const SizedBox(height: 8),
        ],
        FilledButton.icon(
          icon: const Icon(Icons.save_outlined),
          label: Text('Lưu thành mẫu mới của ${draft.name}'),
          onPressed: busy || changed || !draft.canSave ? null : controller.save,
        ),
        ?retry,
      ],
    );
  }
}
