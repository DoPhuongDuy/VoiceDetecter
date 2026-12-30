import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'package:project_1/voice_app.dart';

const _method = MethodChannel('voice_extractor');
const _events = EventChannel('voice_extractor/events');

void main() {
  late MockStreamHandlerEventSink sink;
  late List<MethodCall> calls;

  // Màn hình có chỉ báo động liên tục nên chỉ chờ hết chuyển cảnh.
  Future<void> settle(WidgetTester tester) async {
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));
    await tester.pump();
  }

  Future<void> start(
    WidgetTester tester, {
    bool enrolled = false,
    bool microphone = true,
  }) async {
    tester.view.physicalSize = const Size(1080, 16000);
    addTearDown(tester.view.reset);
    calls = [];
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(_method, (call) async {
      calls.add(call);
      return switch (call.method) {
        'isEnrolled' => enrolled,
        'profiles' when enrolled => {
          'selectedId': 'a',
          'profiles': [
            {'id': 'a', 'name': 'A', 'label': '1', 'createdAt': 0},
          ],
        },
        'requestMicrophone' => microphone,
        'appSettings' => {'developer': true},
        _ => null,
      };
    });
    messenger.setMockStreamHandler(
      _events,
      MockStreamHandler.inline(
        onListen: (_, events) {
          sink = events;
          return null;
        },
      ),
    );
    await tester.pumpWidget(const VoiceApp());
    await settle(tester);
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

  testWidgets('Debug ECAPA mặc định tắt, có thể bật và nghe hai bản', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    await tester.tap(find.byTooltip('Cài đặt'));
    await settle(tester);
    final check = find.widgetWithText(
      CheckboxListTile,
      'Debug ECAPA theo đoạn',
    );
    expect(tester.widget<CheckboxListTile>(check).value, false);
    await tester.tap(check);
    await settle(tester);
    expect(
      (calls.singleWhere((c) => c.method == 'setSegmentProbe').arguments
          as Map)['on'],
      true,
    );
    await tester.pageBack();
    await settle(tester);
    sink.success({...result(), 'sessionId': 'x', 'segmentProbePending': true});
    await settle(tester);
    expect(find.text('Đang phân tích từng đoạn…'), findsOneWidget);
    sink.success({
      'type': 'segmentProbe',
      'sessionId': 'x',
      'data': {
        'windowMs': 2000,
        'stepMs': 1000,
        'segments': [
          {
            'from': 0,
            'to': 32000,
            'startMs': 0,
            'endMs': 2000,
            'rawSimilarity': 0.806,
          },
        ],
      },
    });
    await settle(tester);
    expect(find.textContaining('0.806'), findsOneWidget);
    for (final label in ['gốc', 'đã tách']) {
      await tester.tap(find.byTooltip('Nghe đoạn $label 0.0–2.0 s'));
      await settle(tester);
    }
    expect(
      calls
          .where((c) => c.method == 'playClip')
          .map((c) => (c.arguments as Map)['original']),
      [true, false],
    );
  });

  testWidgets('chưa đăng ký giọng thì chưa thu thử được', (tester) async {
    await start(tester);
    final button = find.ancestor(
      of: find.text('Đăng ký hoặc chọn mẫu giọng trước đã'),
      matching: find.byWidgetPredicate((w) => w is FilledButton),
    );
    expect(tester.widget<FilledButton>(button).onPressed, isNull);
  });

  testWidgets('bốn tab ở thanh dưới, mở Lưu trữ thì mới đọc danh sách tệp', (
    tester,
  ) async {
    await start(tester);
    expect(calls.map((c) => c.method), isNot(contains('audioFiles')));
    await tester.tap(find.text('Lưu trữ'));
    await settle(tester);
    expect(find.text('Tệp âm thanh đã lưu'), findsOneWidget);
    expect(calls.map((c) => c.method), contains('audioFiles'));
    await tester.tap(find.text('Học tập'));
    await settle(tester);
    expect(find.text('Kho học tập'), findsOneWidget);
  });

  testWidgets('nút Cài đặt có ở cả bốn tab, mở cùng một trang', (tester) async {
    await start(tester);
    for (final tab in ['Tách giọng', 'Trò chuyện', 'Lưu trữ', 'Học tập']) {
      await tester.tap(find.text(tab).last);
      await settle(tester);
      await tester.tap(find.byTooltip('Cài đặt'));
      await settle(tester);
      expect(find.text('Lọc thông cao 80 Hz'), findsOneWidget);
      expect(find.text('Tốc độ đọc'), findsOneWidget);
      expect(find.text('Chưa có cài đặt.'), findsOneWidget);
      await tester.pageBack();
      await settle(tester);
    }
  });

  testWidgets('tắt chế độ nhà phát triển thì ẩn phiên test, bật lại thì hiện', (
    tester,
  ) async {
    await start(tester);
    expect(find.text('Phiên test đã lưu'), findsOneWidget);
    for (final shown in [false, true]) {
      await tester.tap(find.byTooltip('Cài đặt'));
      await settle(tester);
      await tester.tap(find.text('Dành cho nhà phát triển'));
      await settle(tester);
      await tester.pageBack();
      await settle(tester);
      expect(
        find.text('Phiên test đã lưu'),
        shown ? findsOneWidget : findsNothing,
      );
    }
  });

  testWidgets('từ chối quyền micro thì báo lỗi và không thu', (tester) async {
    await start(tester, microphone: false);
    await tester.tap(find.text('Đăng ký mẫu mới'));
    await settle(tester);
    await tester.tap(find.text('Bắt đầu thu âm'));
    await settle(tester);
    expect(find.textContaining('Cần quyền micro'), findsOneWidget);
    expect(calls.map((c) => c.method), isNot(contains('startEnroll')));
  });

  testWidgets('đếm ngược có nút hủy, rời màn hình thì báo dừng', (
    tester,
  ) async {
    await start(tester);
    await tester.tap(find.text('Đăng ký mẫu mới'));
    await settle(tester);
    await tester.tap(find.text('Bắt đầu thu âm'));
    await settle(tester);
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
    await settle(tester);
    expect(calls.map((c) => c.method), contains('closeEnroll'));
    expect(calls.map((c) => c.method), isNot(contains('debugEnroll')));
  });

  testWidgets('hiện kết quả và đổi bản khi đang phát', (tester) async {
    await start(tester, enrolled: true);
    sink.success(result());
    await settle(tester);
    expect(find.text('40% → 80%'), findsOneWidget);
    expect(find.text('Nhanh gấp 2.0 lần thời gian thực'), findsOneWidget);

    await tester.tap(find.byTooltip('Phát'));
    await settle(tester);
    await tester.tap(find.text('Gốc'));
    await settle(tester);
    final plays = calls.where((c) => c.method == 'play').toList();
    expect(plays.map((c) => (c.arguments as Map)['separated']), [true, false]);
  });

  testWidgets('hiện sóng âm và độ trễ trong lúc tách trực tiếp', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    await tester.tap(find.text('Bắt đầu thu và tách giọng A'));
    await settle(tester);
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
    await settle(tester);
  });

  testWidgets('bản tách gần như im lặng thì không hiện phần trăm', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    sink.success(result(after: null));
    await settle(tester);
    expect(find.text('Không đủ tiếng nói để đo'), findsOneWidget);
  });

  testWidgets('Khuếch đại và limiter: 4 tổ hợp, chỉnh mức, lưu lại', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    await tester.tap(find.byTooltip('Cài đặt'));
    await settle(tester);
    final gain = find.widgetWithText(
      CheckboxListTile,
      'Khuếch đại trước REAL-TSE',
    );
    final limiter = find.widgetWithText(
      CheckboxListTile,
      'Limiter chống vỡ tiếng',
    );
    expect(tester.widget<CheckboxListTile>(gain).value, false);
    expect(tester.widget<CheckboxListTile>(limiter).value, false);
    final field = find.descendant(
      of: find
          .ancestor(of: find.text('Mức khuếch đại'), matching: find.byType(Row))
          .first,
      matching: find.byType(TextField),
    );
    expect(
      tester.widget<TextField>(field).enabled,
      false,
      reason: 'tắt khuếch đại thì khóa ô nhập mức',
    );

    Map<Object?, Object?> last() =>
        calls.lastWhere((c) => c.method == 'setInputGain').arguments as Map;
    for (final (tap, on, lim) in [
      (gain, true, false),
      (limiter, true, true),
      (gain, false, true),
      (limiter, false, false),
    ]) {
      await tester.tap(tap);
      await settle(tester);
      expect(last(), {'on': on, 'db': 6, 'limiter': lim, 'restore': false});
      expect(tester.widget<CheckboxListTile>(gain).value, on);
      expect(tester.widget<CheckboxListTile>(limiter).value, lim);
    }

    await tester.tap(gain);
    await settle(tester);
    await tester.enterText(field, '40');
    await settle(tester);
    expect(last(), {'on': true, 'db': 40, 'limiter': false, 'restore': false});
    await tester.enterText(field, '99');
    await settle(tester);
    expect(last()['db'], 40, reason: 'quá 40 thì lấy 40');
    final restore = find.widgetWithText(
      CheckboxListTile,
      'Trả về mức gốc sau tách',
    );
    expect(tester.widget<CheckboxListTile>(restore).value, false);
    await tester.tap(restore);
    await settle(tester);
    expect(last(), {'on': true, 'db': 40, 'limiter': false, 'restore': true});
    await tester.enterText(field, '0');
    await settle(tester);
    expect(last()['db'], 0);
  });

  testWidgets('kết quả hiện cấu hình khuếch đại, phiên cũ vẫn mở được', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    sink.success({
      ...result(),
      'inputGain': {
        'on': true,
        'db': 12,
        'limiter': true,
        'appliedDb': 12,
        'limitedPercent': 1.5,
        'maxReductionDb': 3.2,
      },
    });
    await settle(tester);
    expect(
      find.textContaining('Khuếch đại: +12 dB, đã trả về mức gốc sau tách'),
      findsOneWidget,
      reason: 'phiên ghi trước khi có ô này luôn trả về mức gốc',
    );
    expect(
      find.textContaining('Limiter: bật, giảm tối đa 3.2 dB ở 1.5% mẫu'),
      findsOneWidget,
    );
    sink.success({
      ...result(),
      'inputGain': {
        'on': true,
        'db': 20,
        'limiter': true,
        'restore': false,
        'limitedPercent': 0.0,
        'maxReductionDb': 0.0,
      },
    });
    await settle(tester);
    expect(
      find.textContaining('Limiter: bật, không phải giảm lần nào'),
      findsOneWidget,
    );
    expect(
      find.textContaining('Khuếch đại: +20 dB, giữ mức đã khuếch đại'),
      findsOneWidget,
    );
    sink.success(result());
    await settle(tester);
    expect(find.textContaining('Khuếch đại: không ghi'), findsOneWidget);
    expect(find.text('40% → 80%'), findsOneWidget);
  });

  testWidgets('khuếch đại mẫu đăng ký: kéo mức thì lưu cùng cấu hình', (
    tester,
  ) async {
    await start(tester, enrolled: true);
    await tester.tap(find.byTooltip('Cài đặt'));
    await settle(tester);
    final field = find.descendant(
      of: find
          .ancestor(
            of: find.text('2. Khuếch đại, 0 là tắt'),
            matching: find.byType(Row),
          )
          .first,
      matching: find.byType(TextField),
    );
    expect(tester.widget<TextField>(field).controller!.text, '0');
    await tester.enterText(field, '40');
    await settle(tester);
    final saved =
        calls.lastWhere((c) => c.method == 'setEnrollConfig').arguments as Map;
    expect((saved['config'] as Map)['gainDb'], 40);
    await tester.tap(
      find.widgetWithText(CheckboxListTile, '3. Limiter chống vỡ tiếng'),
    );
    await settle(tester);
    final withLimiter =
        calls.lastWhere((c) => c.method == 'setEnrollConfig').arguments as Map;
    expect((withLimiter['config'] as Map)['limiter'], true);
    expect((withLimiter['config'] as Map)['gainDb'], 40);
  });
}
