# Дневник на Kotlin Multiplatform

Интерфейс Compose Multiplatform находится в `kotlin/app/src/commonMain`.
Уведомления используют общий код планирования на Kotlin и системные API
Windows и Android. Хранилище, повторы, миграции, архивы и Dropbox обслуживает
существующий Python-бэкенд через `diary_bridge.py`. В Windows он запускается
локальным процессом. В APK он встроен через Chaquopy.

## Запуск из исходников на Windows

Нужны **JDK 17 x64** и **Python 3.13 x64**. В PowerShell из корня репозитория
укажите путь к установленному JDK. При первом запуске Gradle скачает зависимости.
Для запуска на Windows достаточно JDK, Python и зависимостей из файла ниже.
Задача `:app:runFromSource` открывает окно Compose напрямую из проекта. Gradle
компилирует Kotlin, а приложение запускает `diary_bridge.py` выбранным Python.

```powershell
$env:JAVA_HOME = 'C:\путь\к\jdk-17'
py -3.13 -m venv .venv-kotlin
$diaryPython = (Resolve-Path .\.venv-kotlin\Scripts\python.exe).Path
& $diaryPython -m pip install -r .\kotlin\requirements-desktop.txt
.\kotlin\gradlew.bat -p .\kotlin :app:runFromSource
```

Для следующих запусков достаточно последней команды, если `JAVA_HOME` уже задан.
Запуск автоматически выбирает `.venv-kotlin\Scripts\python.exe`, если файл
существует, иначе используется `python` из `PATH`. Другой интерпретатор можно
указать через `-PdiaryPython`, передав полный путь к `python.exe`.
Чтобы завершить запуск, закройте окно приложения или нажмите Ctrl+C в PowerShell.
При запуске из исходников используются существующие папки `saves` и `settings`
в корне проекта. Для прежних зашифрованных данных нужен прежний `secret.py`
или файл настроек с тем же ключом шифрования.

Для пробного запуска с пустым дневником задайте отдельную папку перед
вызовом Gradle. Для возврата к обычному запуску уберите переменную из PowerShell.

```powershell
$env:DIARY_DATA_DIR = "$env:TEMP\Diary-kotlin-test"
.\kotlin\gradlew.bat -p .\kotlin :app:runFromSource
Remove-Item Env:DIARY_DATA_DIR
```

## Сборка EXE-установщика для Windows

Установите [Inno Setup 6.6 или новее в линейке 6.x](https://jrsoftware.org/isdl.php).
В том же PowerShell после подготовки JDK и Python выполните:

```powershell
& $diaryPython -m pip install pyinstaller==6.14.2
$env:INNO_SETUP_COMPILER = "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe"
.\kotlin\gradlew.bat -p .\kotlin :app:packageWindowsInstaller "-PdiaryPython=$diaryPython"
```

Укажите фактический путь к `ISCC.exe`, если выбрали другой каталог. Установщик
появится в `kotlin/app/build/compose/binaries/main/exe/Diary-Compose-<версия>-x64-Setup.exe`.
Он устанавливает приложение, среду Java и Python-бэкенд для текущего пользователя.
Мастер и окно удаления следуют системной светлой или тёмной теме.

Установщик по умолчанию включает `secret.py` из корня проекта, если файл
существует. При первом запуске с чистым профилем Дневник использует его для
входа в Dropbox. При обновлении локального профиля Windows Дневник копирует
дела, заметки и настройки в `%LOCALAPPDATA%\Diary\dropbox-profile` и открывает
его после переноса. Исходные данные и локальный ключ сохраняются в прежней
папке. Такой установщик содержит ключ шифрования и токены Dropbox.
Для распространения соберите EXE с параметром `-PdiaryIncludeSecret=false`.

Для обновления увеличьте `APP_VERSION` в `Backend/version.py`, соберите и
запустите новый EXE поверх установленной версии. Мастер использует прежнюю
папку установки и предлагает закрыть работающий Дневник. Данные остаются в
`%LOCALAPPDATA%\Diary`. Установщик блокирует откат на более старый номер версии.

Для переносимой сборки используйте следующую команду и переносите папку
`kotlin/app/build/compose/binaries/main/app/Diary` целиком. В ней находится
запускаемый файл `Diary.exe`.

```powershell
.\kotlin\gradlew.bat -p .\kotlin :app:createDistributable "-PdiaryPython=$diaryPython"
```

## Сборка и установка APK

Нужны Android SDK Platform 36, Build-Tools 35.0.0 и Platform-Tools.
Их можно установить в **SDK Manager** Android Studio. Укажите путь к SDK
и примите его лицензии через SDK Manager или `sdkmanager --licenses`.

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\kotlin\gradlew.bat -p .\kotlin :app:assembleUniversalDebug "-PdiaryPython=$diaryPython"
.\kotlin\gradlew.bat -p .\kotlin :app:assembleArm64Debug "-PdiaryPython=$diaryPython"
```

| Вариант | Поддерживаемые ABI | Файл относительно `kotlin/app/build/outputs/apk` |
| --- | --- | --- |
| Универсальный отладочный | `arm64-v8a`, `x86_64` | `universal/debug/app-universal-debug.apk` |
| ARM64 отладочный | `arm64-v8a` | `arm64/debug/app-arm64-debug.apk` |

Оба APK включают среду Python 3.13 и библиотеки и требуют Android 8.0 или новее.
Установите APK через `adb install -r <путь-к-APK>` или откройте файл на телефоне.

Gradle по умолчанию добавляет `secret.py` из корня проекта, если файл существует.
На чистой установке Дневник сразу использует эти настройки для входа в Dropbox.
APK с `secret.py` содержит ключ шифрования и токены Dropbox. Для APK,
который будут распространять, добавьте `-PdiaryIncludeSecret=false`.

Для отладки в Android Studio откройте папку `kotlin`, дождитесь синхронизации
Gradle, выберите конфигурацию `app` и устройство, затем нажмите **Run**.

### Подписанная сборка для распространения

Создайте хранилище ключей через **Build → Generate Signed Bundle / APK**
в Android Studio или через `keytool`. Укажите путь к хранилищу в
`DIARY_KEYSTORE`, пароли в `DIARY_STORE_PASSWORD` и `DIARY_KEY_PASSWORD`,
а псевдоним в `DIARY_KEY_ALIAS`. Соберите APK:

```powershell
.\kotlin\gradlew.bat -p .\kotlin :app:assembleUniversalRelease "-PdiaryPython=$diaryPython" "-PdiaryVersionCode=2" -PdiaryIncludeSecret=false
.\kotlin\gradlew.bat -p .\kotlin :app:assembleArm64Release "-PdiaryPython=$diaryPython" "-PdiaryVersionCode=2" -PdiaryIncludeSecret=false
```

Подписанные файлы находятся в `kotlin/app/build/outputs/apk`:
`universal/release/app-universal-release.apk` и `arm64/release/app-arm64-release.apk`.
Без настроенного ключа Gradle выпускает файлы с суффиксом `-unsigned.apk`.
Для обновлений используйте тот же ключ и увеличивайте `diaryVersionCode`.
На ARM64-устройстве между вариантами можно перейти с сохранением данных,
если подпись совпадает и `diaryVersionCode` новой сборки равен текущему или выше.

## Перенос данных и настройка Dropbox

У версии Compose собственный идентификатор Android `ru.diary.compose`, поэтому
она устанавливается рядом со старой. В старом приложении сохраните архив
данных через настройки. В новом откройте **Аккаунт → Восстановить из ZIP**.
Тот же экран доступен через **Настройки → Общие настройки → Данные и Dropbox**.
Если вы настроили Dropbox, можно также войти в прежний облачный аккаунт.
Архив переносит дела, заметки, группы и вложения. Для переноса в установленный
клиент Windows подойдёт тот же архив.

При запуске Windows из исходников бэкенд читает `secret.py` из корня проекта.
Для сборки без `secret.py` можно создать приватный `diary-config.json` из
этого же файла отдельно от дистрибутива.

```powershell
py -3.13 .\kotlin\prepare_dropbox_config.py
```

Если в Android-сборку не включён `secret.py`, на первом экране выберите
**Подключить Dropbox из файла** и откройте `diary-config.json`. Для установленной версии Windows
поместите файл в `%LOCALAPPDATA%\Diary` до первого запуска.
Для существующего аккаунта используйте прежнюю фразу шифрования.
Получение ключа и токенов описано в [README.md](README.md#получение-ключа-и-токенов-dropbox).

Если клиент уже запускался в локальном режиме, сначала сохраните локальные
данные через **Аккаунт → Сохранить ZIP**. Настройте Dropbox на чистой установке
Android или в отдельной папке Windows через `DIARY_DATA_DIR`. Затем импортируйте
архив или войдите в прежний аккаунт. Файл конфигурации содержит ключи доступа
и фразу шифрования. Храните его отдельно от дистрибутивов.

## Уведомления

В разделе **Настройки → Уведомления** задаются интервал, тихие часы и
уведомления о важных делах и дедлайнах на завтра. У отдельного дела можно
включить напоминание в форме редактирования.

- **Windows.** Системные уведомления появляются, пока Дневник запущен.
- **Android.** Разрешите уведомления. Дневник сохраняет расписание на телефоне
  и показывает напоминания при закрытом приложении. После перезагрузки или
  пропуска сигнала резервная проверка восстанавливает расписание. Для более
  точного времени включите **Точные напоминания**. В режиме энергосбережения
  Android может задерживать уведомления.
- **Xiaomi HyperOS.** Нажмите **Изменить ограничение батареи** и выберите
  **Без ограничений**. Если открылся список приложений, найдите в нём Дневник.
  Затем откройте **Фоновый автозапуск** и включите его для Дневника.
  После принудительной остановки через настройки Android откройте Дневник снова.

В этом же разделе можно нажать **Проверить уведомления**.

## Оформление и действия

Compose использует исходные палитры, шрифты и растровые версии иконок. В **Настройки → Кастомизация**
можно менять оформление, обои, расположение панелей и загружать свой набор
иконок из ZIP. Переключатель анимаций находится в **Общие настройки**.
«Поймай галочку» появляется при длительной загрузке. Игру также можно открыть
в разделе **Игра при загрузке**.

В редакторе записи разверните **Прикрепление файлов**. Здесь можно вставить
изображение или файлы из буфера и обрезать либо повернуть картинку. Правки
сохраняются вместе с записью. На Android из буфера вставляются объекты,
которые система предоставляет приложению как файлы.

Клиент проверяет GitHub Releases и предлагает скачать новую сборку. Для
версии Compose публикуйте артефакты с `-Compose-` в имени, например
`Diary-Compose-3.15.1-x64-Setup.exe`, `Diary-Compose-3.15.1-universal.apk`
и `Diary-Compose-3.15.1-arm64-v8a.apk`.

Liquid Glass воспроизведён градиентами Compose. Формы и скорости движения
пяти вариантов обоев перенесены из Flet. Нативные диалоги, отрисовка стекла
и часть переходов отличаются от Flet.

Старый веб-клиент запускается по своей инструкции в [README.md](README.md).
