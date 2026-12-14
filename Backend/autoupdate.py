import threading
import time


class AutoUpdateService:
    """Фоновый сервис автоматического обновления дел из облака.

    Раз в заданный интервал (по умолчанию 10 минут) в отдельном потоке
    записывает дату и время обновления в
    saves/user_data/last_update_tasks.txt и запускает on_refresh,
    который синхронизирует данные и обновляет открытый список дел.
    """


    DEFAULT_INTERVAL_MINUTES = 10

    def __init__(self, page, back2, on_refresh=None, interval_minutes=DEFAULT_INTERVAL_MINUTES, *, on_minute=None):
        self.on_minute = on_minute
        self.page = page
        self.back2 = back2
        self.on_refresh = on_refresh
        self.interval_seconds = interval_minutes * 60
        self.stop_event = threading.Event()
        self.worker = None

    def start(self):
        """Запускает фоновый поток автообновления (если он ещё не запущен)."""
        if self.worker and self.worker.is_alive():
            return
        self.stop_event.clear()
        self.worker = threading.Thread(target=self._run, daemon=True)
        self.worker.start()

    def stop(self):
        """Останавливает фоновый поток автообновления."""
        self.stop_event.set()

    def _run(self):
        # stop_event.wait(...) возвращает True, если событие установили
        # (значит, нужно остановиться), и False по истечении таймаута
        # (значит, пришло время очередного обновления).
        next_refresh = time.monotonic() + self.interval_seconds
        minute = int(time.time() // 60)
        while True:
            delay = next_refresh - time.monotonic()
            if self.on_minute:
                delay = min(delay, 60 - time.time() % 60)
            if self.stop_event.wait(delay):
                return
            current = int(time.time() // 60)
            if self.on_minute and current != minute:
                minute = current
                try:
                    self.page.run_task(self.on_minute)
                except Exception as ex:
                    print(f"Не удалось проверить отложенные дела: {ex}")
            if time.monotonic() >= next_refresh:
                self._update_once()
                next_refresh = time.monotonic() + self.interval_seconds

    def _update_once(self):
        try:
            self.back2.write_last_update_tasks()
        except Exception as ex:
            print(f"Автообновление: не удалось записать время обновления: {ex}")

        if self.on_refresh is not None:
            try:
                # Передаём корутину в event loop страницы.
                self.page.run_task(self.on_refresh)
            except Exception as ex:
                print(f"Автообновление: не удалось обновить интерфейс: {ex}")
