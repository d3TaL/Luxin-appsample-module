# AppSample Export (Android / Kotlin)

Отдельное приложение: WebView → вход в AppSample → экспорт меток в `progress_by_type.json`.

## Поток

1. Открывается https://genshin-impact-map.appsample.com/
2. Пользователь входит через Google
3. Кнопка **Экспорт меток** инжектит `appsample-export.js` и читает прогресс
4. JSON сохраняется в `files/exports/progress_by_type.json` и отдаётся через Share

Формат:

```json
{
  "o5": ["304", "314"],
  "o17": ["12", "45"]
}
```

## Сборка локально

```bash
# нужен Android SDK + JDK 17
gradle wrapper --gradle-version 8.9   # один раз, если нет gradlew
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## GitHub Actions

Workflow: `.github/workflows/build-apk.yml`

- на push/PR/workflow_dispatch собирает **debug APK**
- артефакт: `appsample-export-debug`

Если в репозитории ещё нет `gradlew`, workflow попробует сгенерировать wrapper. Надёжнее один раз закоммитить wrapper:

```bash
gradle wrapper --gradle-version 8.9
git add gradlew gradlew.bat gradle/wrapper
```

## Структура

```
app/src/main/
  assets/appsample-export.js   # JS-модуль экспорта
  java/com/appsample/export/
    MainActivity.kt            # WebView + UI
    JsBridge.kt                # JS → Kotlin
  res/layout/activity_main.xml
```

## Интеграция с основным приложением

**Вариант A — отдельное приложение (как сейчас)**  
Share JSON / копирование файла / `adb pull`:

```bash
adb exec-out run-as com.appsample.export cat files/exports/progress_by_type.json
```

**Вариант B — implicit intent**  
Другое приложение может открыть экспорт:

```kotlin
startActivity(Intent("com.appsample.export.ACTION_EXPORT"))
```

**Вариант C — встроить модуль**  
Скопируй `MainActivity` / `JsBridge` / asset в свой пакет; package name поменяй в `applicationId`.

## Замечания

- Нужен интернет и вход Google внутри WebView (cookies / third-party cookies включены).
- Если экспорт даёт 0 меток — подожди полной загрузки карты и фильтров, повтори.
- Release-подпись в CI не настроена (только debug). Для Play Store добавь signing secrets отдельно.
