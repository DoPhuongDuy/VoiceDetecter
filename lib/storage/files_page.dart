import 'dart:async';

import 'package:material_ui/material_ui.dart';

import '../separation/voice_engine.dart';
import '../settings/app_settings.dart';
import '../settings/settings_page.dart';
import 'test_data.dart';

/// Các tệp âm thanh đã lưu trên máy: nghe, gửi cho người khác, hoặc mở bằng ứng dụng khác.
class FilesPage extends StatefulWidget {
  const FilesPage({
    super.key,
    required this.settings,
    required this.engine,
    required this.onOpenSettings,
    this.active = true,
  });

  final AppSettings settings;
  final VoiceEngine engine;
  final VoidCallback onOpenSettings;

  /// Tab đang mở; mỗi lần mở thì đọc lại danh sách tệp.
  final bool active;

  @override
  State<FilesPage> createState() => _FilesPageState();
}

class _FilesPageState extends State<FilesPage> {
  List<AudioFile>? _files;
  String _filter = 'all';

  @override
  void initState() {
    super.initState();
    if (widget.active) unawaited(_load());
  }

  @override
  void didUpdateWidget(FilesPage old) {
    super.didUpdateWidget(old);
    if (widget.active && !old.active) unawaited(_load());
    if (!widget.active && old.active) _stopPlaying();
  }

  @override
  void dispose() {
    _stopPlaying();
    super.dispose();
  }

  /// Rời tab thì dừng tệp đang phát.
  void _stopPlaying() {
    final playing = widget.engine.playingFile;
    if (playing != null) unawaited(widget.engine.toggleFile(playing));
  }

  Future<void> _load() async {
    final files = await widget.engine.audioFiles();
    if (mounted) setState(() => _files = files);
  }

  @override
  Widget build(BuildContext context) {
    final engine = widget.engine;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Tệp âm thanh đã lưu'),
        actions: [
          IconButton(
            tooltip: 'Tải lại',
            icon: const Icon(Icons.refresh),
            onPressed: _load,
          ),
          SettingsButton(onPressed: widget.onOpenSettings),
        ],
      ),
      body: ListenableBuilder(
        listenable: Listenable.merge([engine, widget.settings]),
        builder: (context, _) {
          final developer = widget.settings.developer;
          final all = _files;
          if (all == null)
            return const Center(child: CircularProgressIndicator());
          final shown = all
              .where(
                (f) => switch (_filter) {
                  'enroll' => f.kind == 'enroll',
                  'session' => f.isSession,
                  _ => true,
                },
              )
              .toList();
          return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (engine.error case final message?)
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
                  child: Text(
                    message,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ),
              Padding(
                padding: const EdgeInsets.fromLTRB(16, 8, 16, 4),
                child: SegmentedButton<String>(
                  segments: const [
                    ButtonSegment(value: 'all', label: Text('Tất cả')),
                    ButtonSegment(value: 'enroll', label: Text('Đăng ký')),
                    ButtonSegment(value: 'session', label: Text('Phiên test')),
                  ],
                  selected: {_filter},
                  onSelectionChanged: (s) => setState(() => _filter = s.single),
                ),
              ),
              if (developer)
                Padding(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 16,
                    vertical: 4,
                  ),
                  child: Text(
                    '${shown.length} tệp. Bấm ▶ để nghe, biểu tượng chia sẻ để gửi qua Zalo, '
                    'Gmail, Drive…, hoặc ⋮ để mở bằng ứng dụng khác. Cắm cáp USB thì chép được cả thư mục '
                    '${engine.testDataDir ?? 'test_data'}.',
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
              const Divider(height: 1),
              Expanded(
                child: shown.isEmpty
                    ? const Center(child: Text('Chưa có tệp nào.'))
                    : ListView.builder(
                        itemCount: shown.length,
                        itemBuilder: (context, i) => _FileTile(
                          engine: engine,
                          file: shown[i],
                          developer: developer,
                        ),
                      ),
              ),
            ],
          );
        },
      ),
    );
  }
}

class _FileTile extends StatelessWidget {
  const _FileTile({
    required this.engine,
    required this.file,
    required this.developer,
  });

  /// Hiện bộ lọc đã dùng và đường dẫn tệp.
  final bool developer;
  final VoiceEngine engine;
  final AudioFile file;

  @override
  Widget build(BuildContext context) {
    final playing = engine.playingFile == file.path;
    final t = file.modified;
    final date =
        '${t.day.toString().padLeft(2, '0')}/${t.month.toString().padLeft(2, '0')} '
        '${t.hour.toString().padLeft(2, '0')}:${t.minute.toString().padLeft(2, '0')}';
    return ListTile(
      leading: IconButton(
        tooltip: playing ? 'Dừng' : 'Nghe ${file.title}',
        icon: Icon(playing ? Icons.stop_circle : Icons.play_circle),
        onPressed: () => engine.toggleFile(file.path),
      ),
      title: Text(file.title),
      subtitle: Text(
        !developer
            ? '${file.group} · $date · ${file.seconds.toStringAsFixed(1)} s'
            : '${file.group}${file.isSession ? '' : (file.highPass ? ', có lọc thông cao 80 Hz' : ', không lọc')} · $date · ${file.seconds.toStringAsFixed(1)} s · ${file.size}\n${file.folder}/${file.name}',
      ),
      isThreeLine: developer,
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          IconButton(
            tooltip: 'Gửi tệp này',
            icon: const Icon(Icons.share),
            onPressed: () => engine.shareFile(file.path),
          ),
          PopupMenuButton<String>(
            tooltip: 'Thêm',
            onSelected: (action) => switch (action) {
              'open' => engine.openFile(file.path),
              _ => engine.shareFile(file.path, wholeSession: true),
            },
            itemBuilder: (_) => [
              const PopupMenuItem(
                value: 'open',
                child: Text('Mở bằng ứng dụng khác'),
              ),
              if (file.isSession)
                const PopupMenuItem(
                  value: 'session',
                  child: Text('Gửi cả phiên'),
                ),
            ],
          ),
        ],
      ),
    );
  }
}
