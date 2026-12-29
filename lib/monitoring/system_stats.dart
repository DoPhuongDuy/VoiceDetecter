import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../separation/voice_engine.dart';

/// Một lần đo RAM/CPU của app so với cả máy.
class StatsSnapshot {
  StatsSnapshot.fromMap(Map<Object?, Object?> m)
    : adbCpuAvailable = m['adbCpuAvailable'] == true,
      appRamMb = (m['appRamMb']! as num).toDouble(),
      systemRamTotalMb = (m['systemRamTotalMb']! as num).toDouble(),
      systemRamUsedMb = (m['systemRamUsedMb']! as num).toDouble(),
      appCpuPercent = (m['appCpuPercent'] as num?)?.toDouble(),
      deviceCpuPercent = (m['deviceCpuPercent'] as num?)?.toDouble(),
      cores = (m['cores']! as num).toInt(),
      threads = (m['threads'] as num?)?.toInt();

  /// RAM app đang giữ (RSS của tiến trình, gồm mọi luồng và model đã nạp).
  final double appRamMb;
  final double systemRamTotalMb;
  final double systemRamUsedMb;

  /// CPU app dùng, tính trên toàn bộ năng lực máy (100% = mọi lõi chạy hết).
  final double? appCpuPercent;

  final bool adbCpuAvailable;

  /// CPU cả máy, null khi không có mẫu mới.
  final double? deviceCpuPercent;
  final int cores;
  final int? threads;

  double get appRamPercent => 100 * appRamMb / systemRamTotalMb;
  double get systemRamPercent => 100 * systemRamUsedMb / systemRamTotalMb;
}

/// Thanh nhỏ hiện RAM/CPU của app, cập nhật mỗi giây khi đang hiện trên màn hình.
class ResourceBar extends StatefulWidget {
  const ResourceBar({super.key});

  @override
  State<ResourceBar> createState() => _ResourceBarState();
}

class _ResourceBarState extends State<ResourceBar> {
  static const _channel = MethodChannel('voice_extractor');
  StreamSubscription<Object?>? _events;
  StatsSnapshot? _last;
  bool _expanded = false;

  @override
  void initState() {
    super.initState();
    _events = voiceEvents.listen((event) {
      final e = event! as Map<Object?, Object?>;
      if (e['type'] == 'stats')
        setState(() => _last = StatsSnapshot.fromMap(e));
    });
    unawaited(_channel.invokeMethod<void>('watchStats', {'on': true}));
  }

  @override
  void dispose() {
    unawaited(_channel.invokeMethod<void>('watchStats', {'on': false}));
    unawaited(_events?.cancel());
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final s = _last;
    final style = theme.textTheme.labelMedium;
    if (s == null) return const SizedBox.shrink();
    final cpu = s.appCpuPercent == null
        ? '…'
        : '${s.appCpuPercent!.toStringAsFixed(0)}%';
    final device = s.deviceCpuPercent;
    final source = s.adbCpuAvailable ? ' (ADB)' : '';
    final deviceText = device != null
        ? 'CPU cả máy$source ${device.toStringAsFixed(1)}%.'
        : s.adbCpuAvailable
        ? 'CPU cả máy: chạy tool/device_cpu.ps1 trên PC khi kết nối ADB.'
        : 'CPU cả máy: chưa có số liệu.';
    final summary =
        'RAM ${s.appRamMb.toStringAsFixed(0)} MB (${s.appRamPercent.toStringAsFixed(1)}%) · CPU $cpu';
    return Material(
      color: theme.colorScheme.surfaceContainer,
      child: InkWell(
        onTap: () => setState(() => _expanded = !_expanded),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  Icon(
                    Icons.memory,
                    size: 16,
                    color: theme.colorScheme.onSurfaceVariant,
                  ),
                  const SizedBox(width: 6),
                  Expanded(child: Text(summary, style: style)),
                  Icon(
                    _expanded ? Icons.expand_more : Icons.expand_less,
                    size: 16,
                  ),
                ],
              ),
              if (_expanded) ...[
                const SizedBox(height: 4),
                Text(
                  'RAM: app ${s.appRamMb.toStringAsFixed(0)} MB / máy ${s.systemRamTotalMb.toStringAsFixed(0)} MB '
                  '(${s.appRamPercent.toStringAsFixed(1)}%). Cả máy đang dùng '
                  '${s.systemRamUsedMb.toStringAsFixed(0)} MB (${s.systemRamPercent.toStringAsFixed(0)}%).',
                  style: style,
                ),
                Text(
                  'CPU: app $cpu tổng năng lực ${s.cores} lõi'
                  '${s.appCpuPercent == null ? '' : ' (≈ ${(s.appCpuPercent! * s.cores / 100).toStringAsFixed(1)} lõi chạy hết)'}. '
                  '$deviceText',
                  style: style,
                ),
                Text(
                  'Đo cả tiến trình app: tách âm, VAD, chép lời, ghi âm đều là luồng trong cùng tiến trình'
                  '${s.threads == null ? '' : ' (${s.threads} luồng)'}. Giọng đọc của Google không tính.',
                  style: style?.copyWith(
                    color: theme.colorScheme.onSurfaceVariant,
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
