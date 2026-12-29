import 'package:material_ui/material_ui.dart';

import 'enroll.dart';

Color levelColor(BuildContext context, QualityLevel level) {
  final colors = Theme.of(context).colorScheme;
  final dark = Theme.of(context).brightness == Brightness.dark;
  return switch (level) {
    QualityLevel.good =>
      dark ? const Color(0xFF81C784) : const Color(0xFF2E7D32),
    QualityLevel.warn =>
      dark ? const Color(0xFFFFB74D) : const Color(0xFF9A5B00),
    QualityLevel.bad => colors.error,
    QualityLevel.unknown => colors.onSurfaceVariant,
  };
}

IconData levelIcon(QualityLevel level) => switch (level) {
  QualityLevel.good => Icons.check_circle_outline,
  QualityLevel.warn => Icons.warning_amber,
  QualityLevel.bad => Icons.error_outline,
  QualityLevel.unknown => Icons.info_outline,
};

/// Một dòng nhận xét kèm biểu tượng theo mức.
class EnrollNote extends StatelessWidget {
  const EnrollNote(this.text, this.level, {super.key});

  final String text;
  final QualityLevel level;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.only(bottom: 10),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Icon(levelIcon(level), size: 20, color: levelColor(context, level)),
        const SizedBox(width: 8),
        Expanded(child: Text(text)),
      ],
    ),
  );
}
