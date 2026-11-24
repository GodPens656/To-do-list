import 'package:flet/flet.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:timezone/timezone.dart' as tz;

class FletLocalNotificationsService extends FletService {
  final FlutterLocalNotificationsPlugin _plugin =
      FlutterLocalNotificationsPlugin();
  Future<void>? _initialization;

  static const _instantChannel = AndroidNotificationChannel(
    'flet_channel',
    'Flet Notifications',
    importance: Importance.max,
  );
  static const _scheduledChannel = AndroidNotificationChannel(
    'flet_channel_scheduled',
    'Scheduled Notifications',
    description: 'Scheduled reminders',
    importance: Importance.max,
  );

  FletLocalNotificationsService({required super.control});

  AndroidFlutterLocalNotificationsPlugin get _android => _plugin
      .resolvePlatformSpecificImplementation<
        AndroidFlutterLocalNotificationsPlugin
      >()!;

  @override
  void init() {
    super.init();
    control.addInvokeMethodListener(_onInvokeMethod);
  }

  Future<void> _initNotifications() async {
    final initialized = await _plugin.initialize(
      const InitializationSettings(
        android: AndroidInitializationSettings('@mipmap/ic_launcher'),
      ),
    );
    if (initialized != true) {
      throw StateError('Android notification initialization failed');
    }
    await _android.createNotificationChannel(_instantChannel);
    await _android.createNotificationChannel(_scheduledChannel);
  }

  Future<void> _ensureInitialized() async {
    final initialization = _initialization ??= _initNotifications();
    try {
      await initialization;
    } catch (_) {
      if (identical(_initialization, initialization)) {
        _initialization = null;
      }
      rethrow;
    }
  }

  NotificationDetails _details(AndroidNotificationChannel channel) =>
      NotificationDetails(
        android: AndroidNotificationDetails(
          channel.id,
          channel.name,
          channelDescription: channel.description,
          importance: channel.importance,
          priority: Priority.high,
        ),
      );

  Future<dynamic> _onInvokeMethod(String name, dynamic args) async {
    await _ensureInitialized();
    switch (name) {
      case 'show':
        await _plugin.show(
          args['id'] ?? 0,
          args['title'] ?? '',
          args['body'] ?? '',
          _details(_instantChannel),
        );
        break;
      case 'schedule':
        await _schedule(
          args['id'] ?? 0,
          args['title'] ?? '',
          args['body'] ?? '',
          args['delay_seconds'] ?? 10,
        );
        break;
      case 'cancel_all':
        await _plugin.cancelAll();
        break;
      default:
        throw UnsupportedError('Unknown notification operation: $name');
    }
    return null;
  }

  Future<void> _schedule(
    int id,
    String title,
    String body,
    int delaySeconds,
  ) async {
    final canScheduleExact = await _android.canScheduleExactNotifications();
    final scheduleMode = canScheduleExact == true
        ? AndroidScheduleMode.exactAllowWhileIdle
        : AndroidScheduleMode.inexactAllowWhileIdle;
    // Python supplies an elapsed delay. UTC keeps that delay independent of
    // Android's timezone name or a clock change during the interval.
    final scheduledDate = tz.TZDateTime.now(
      tz.UTC,
    ).add(Duration(seconds: delaySeconds));
    await _plugin.zonedSchedule(
      id,
      title,
      body,
      scheduledDate,
      _details(_scheduledChannel),
      androidScheduleMode: scheduleMode,
      uiLocalNotificationDateInterpretation:
          UILocalNotificationDateInterpretation.absoluteTime,
    );
  }

  @override
  void dispose() {
    control.removeInvokeMethodListener(_onInvokeMethod);
    super.dispose();
  }
}
