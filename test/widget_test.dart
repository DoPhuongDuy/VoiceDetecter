import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'package:project_1/voice_app.dart';

const _method = MethodChannel('voice_extractor');
const _events = EventChannel('voice_extractor/events');

void main() {
  late MockStreamHandlerEventSink sink;
  late List<MethodCall> calls;

  Future<void> start(WidgetTester tester, {bool enrolled = false, bool microphone = true}) async {
    tester.view.physicalSize = const Size(1080, 4000);
    addTearDown(tester.view.reset);
    calls = [];
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(_method, (call) async {
      calls.add(call);
      return switch (call.method) {
        'isEnrolled' => enrolled,
        'requestMicrophone' => microphone,
        'appSettings' => {'developer': true},
        _ => null,
      };
    });
    messenger.setMockStreamHandler(
      _events,
      MockStreamHandler.inline(onListen: (_, events) => sink = events),
    );
    await tester.pumpWidget(const VoiceApp());
    await tester.pumpAndSettle();
  }

  Map<String, Object?> result({double? after = 0.8}) => {
    'type': 'result',
    'seconds': 10.0,
    'rtf': 0.5,
    'latencyMs': 152,
    'similarityBefore': 0.4,
    'similarityAfter': after,
    'sdrBefore': null,
    'sdrAfter': null,
    'originalWave': List.filled(160, 0.5),
    'separatedWave': List.filled(160, 0.2),
  };

  testWidgets('chưa đăng ký giọng thì chưa thu thử được', (tester) async {
    await start(tester);
    final button = find.widgetWithText(FilledButton, 'Đăng ký giọng trước đã');
    expect(tester.widget<FilledButton>(button).onPressed, isNull);
  });

  testWidgets('bốn tab ở thanh dưới, mở Lưu trữ thì mới đọc danh sách tệp', (tester) async {
    await start(tester);
    expect(calls.map((c) => c.method), isNot(contains('audioFiles')));
    await tester.tap(find.text('Lưu trữ'));
    await tester.pumpAndSettle();
    expect(find.text('Tệp âm thanh đã lưu'), findsOneWidget);
    expect(calls.map((c) => c.method), contains('audioFiles'));
    await tester.tap(find.text('Học tập'));
    await tester.pumpAndSettle();
    expect(find.text('Kho học tập'), findsOneWidget);
  });

  testWidgets('nút Cài đặt có ở cả bốn tab, mở cùng một trang', (tester) async {
    await start(tester);
    for (final tab in ['Tách giọng', 'Trò chuyện', 'Lưu trữ', 'Học tập']) {
      await tester.tap(find.text(tab).last);
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Cài đặt'));
      await tester.pumpAndSettle();
      expect(find.text('Lọc thông cao 80 Hz'), findsOneWidget);
      expect(find.text('Tốc độ đọc'), findsOneWidget);
      expect(find.text('Chưa có cài đặt.'), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
    }
  });

  testWidgets('tắt chế độ nhà phát triển thì ẩn phiên test, bật lại thì hiện', (tester) async {
    await start(tester);
    expect(find.text('Phiên test đã lưu'), findsOneWidget);
    for (final shown in [false, true]) {
      await tester.tap(find.byTooltip('Cài đặt'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Dành cho nhà phát triển'));
      await tester.pumpAndSettle();
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(find.text('Phiên test đã lưu'), shown ? findsOneWidget : findsNothing);
    }
  });

  testWidgets('từ chối quyền micro thì báo lỗi và không thu', (tester) async {
    await start(tester, microphone: false);
    await tester.tap(find.text('Đăng ký mẫu mới'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Bắt đầu thu âm'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Cần quyền micro'), findsOneWidget);
    expect(calls.map((c) => c.method), isNot(contains('startEnroll')));
  });

  testWidgets('đếm ngược có nút hủy, rời màn hình thì báo dừng', (tester) async {
    await start(tester);
    await tester.tap(find.text('Đăng ký mẫu mới'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Bắt đầu thu âm'));
    await tester.pumpAndSettle();
    expect(calls.map((c) => c.method), contains('startEnroll'));
    sink.success({'type': 'state', 'value': 'countdown', 'enrolled': false});
    sink.success({'type': 'enrollCountdown', 'left': 3});
    await tester.pump();
    await tester.pump();
    expect(find.text('3'), findsOneWidget);
    await tester.tap(find.text('Hủy'));
    await tester.pump();
    expect(calls.map((c) => c.method), contains('cancelEnroll'));
    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(calls.map((c) => c.method), contains('closeEnroll'));
    expect(calls.map((c) => c.method), isNot(contains('debugEnroll')));
  });

  testWidgets('hiện kết quả và đổi bản khi đang phát', (tester) async {
    await start(tester, enrolled: true);
    sink.success(result());
    await tester.pumpAndSettle();
    expect(find.text('40% → 80%'), findsOneWidget);
    expect(find.text('Nhanh gấp 2.0 lần thời gian thực'), findsOneWidget);

    await tester.tap(find.byTooltip('Phát'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Gốc'));
    await tester.pumpAndSettle();
    final plays = calls.where((c) => c.method == 'play').toList();
    expect(plays.map((c) => (c.arguments as Map)['separated']), [true, false]);
  });

  testWidgets('hiện sóng âm và độ trễ trong lúc tách trực tiếp', (tester) async {
    await start(tester, enrolled: true);
    await tester.tap(find.text('Bắt đầu thu'));
    await tester.pumpAndSettle();
    final take = calls.singleWhere((c) => c.method == 'startTake');
    expect((take.arguments as Map)['listen'], isTrue);

    sink.success({'type': 'state', 'value': 'recording', 'enrolled': true});
    sink.success({
      'type': 'live',
      'original': [0.5, 0.5],
      'separated': [0.2, 0.2],
      'delayMs': 230,
      'audible': true,
    });
    await tester.pump();
    await tester.pump();
    expect(find.text('Đã tách, trực tiếp'), findsOneWidget);
    expect(find.text('Trễ 230 ms, đang phát trực tiếp'), findsOneWidget);
    sink.success({'type': 'state', 'value': 'idle', 'enrolled': true});
    await tester.pumpAndSettle();
  });

  testWidgets('bản tách gần như im lặng thì không hiện phần trăm', (tester) async {
    await start(tester, enrolled: true);
    sink.success(result(after: null));
    await tester.pumpAndSettle();
    expect(find.text('Không đủ tiếng nói để đo'), findsOneWidget);
  });
}
