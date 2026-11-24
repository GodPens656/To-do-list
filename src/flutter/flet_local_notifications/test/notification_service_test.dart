import 'package:flet/flet.dart';
import 'package:flet_local_notifications/src/flet_local_notifications.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('dexterous.com/flutter/local_notifications');
  const timeout = Duration(seconds: 1);
  const reminder = {'id': 100000, 'title': 'To-do', 'delay_seconds': 60};
  late Control control;
  late FletLocalNotificationsService service;

  setUp(() {
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    AndroidFlutterLocalNotificationsPlugin.registerWith();
    final backend = FletBackend(
      pageUri: Uri(),
      assetsDir: '',
      multiView: false,
      extensions: [],
    );
    control = Control(
      id: 10,
      type: 'flet_local_notifications',
      properties: {},
      backend: backend,
    );
    service = FletLocalNotificationsService(control: control)..init();
  });

  tearDown(() {
    service.dispose();
    binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, null);
    debugDefaultTargetPlatformOverride = null;
  });

  for (final canScheduleExact in [true, false]) {
    test(
      'cancels and replaces alarms with exact access $canScheduleExact',
      () async {
        final calls = <MethodCall>[];
        binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, (
          call,
        ) async {
          calls.add(call);
          return switch (call.method) {
            'initialize' => true,
            'canScheduleExactNotifications' => canScheduleExact,
            _ => null,
          };
        });

        await control.invokeMethod('cancel_all', {}, timeout);
        await control.invokeMethod('schedule', reminder, timeout);

        expect(calls.map((call) => call.method), [
          'initialize',
          'createNotificationChannel',
          'createNotificationChannel',
          'cancelAll',
          'canScheduleExactNotifications',
          'zonedSchedule',
        ]);
        final arguments = calls.last.arguments as Map;
        expect(arguments['id'], reminder['id']);
        expect(arguments['timeZoneName'], 'UTC');
        expect(
          arguments['platformSpecifics']['scheduleMode'],
          canScheduleExact ? 'exactAllowWhileIdle' : 'inexactAllowWhileIdle',
        );
      },
    );
  }

  test(
    'returns an initialization error and retries on the next call',
    () async {
      var initAttempts = 0;
      binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, (
        call,
      ) async {
        if (call.method == 'initialize') {
          return ++initAttempts > 1;
        }
        return null;
      });

      await expectLater(
        control.invokeMethod('cancel_all', {}, timeout),
        throwsStateError,
      );
      await control.invokeMethod('cancel_all', {}, timeout);
      expect(initAttempts, 2);
    },
  );
}
