import 'package:flet/flet.dart';
import 'package:flutter/widgets.dart';
import 'flet_local_notifications.dart';

class Extension extends FletExtension {
  @override
  Widget? createWidget(Key? key, Control control) {
    return null;
  }

  @override
  FletService? createService(Control control) {
    if (control.type == "flet_local_notifications") {
      return FletLocalNotificationsService(control: control);
    }
    return null;
  }
}
