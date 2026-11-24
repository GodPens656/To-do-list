import flet as ft


@ft.control("flet_local_notifications")
class LocalNotifications(ft.Service):
    """
    Local notifications service for Android.
    """

    async def show_notification(self, title: str, body: str, id: int = 0):
        await self._invoke_method("show", {
            "id": id,
            "title": title,
            "body": body,
        })

    async def schedule_notification(
        self, title: str, body: str, delay_seconds: int, id: int = 0
    ):
        await self._invoke_method("schedule", {
            "id": id,
            "title": title,
            "body": body,
            "delay_seconds": delay_seconds,
        })

    async def cancel_all_notifications(self):
        await self._invoke_method("cancel_all", {})
