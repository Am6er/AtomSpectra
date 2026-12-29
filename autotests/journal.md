# Журнал проверки спектрограмм

28.12.2026, время московское. Ветка `aswfv8`, исходная ревизия `344c157`.
В журнал включены выдержки из Gradle и сверка результатов JUnit XML и JaCoCo.
Состояние и порядок продолжения работы описаны в [README](README.md).
Вклад DeepSeek в коммит `195a6be` и рекомендации для следующей серии
собраны в [разборе параллельной работы](deepseek.md).

## Ход проверки

| Запуск | Что установлено |
| --- | --- |
| 29a | Прошли 761/761 сценариев и 221/221 E2E. JaCoCo показал 19 077/19 168 строк и 16 088/17 623 ветви. |
| Целевые проверки | Добавлено 18 сценариев, из них 7 E2E. Три сбоя во время сверки или восстановления копии и три сбоя повтора из настроек воспроизведены до исправления. См. [регрессии](regressions.md) в SpectrogramStorageTest и SpectrogramEndToEndTest. |
| 30a, 09:30 | В общем прогоне Android упал один тест из 594. Метод `SpectrogramStorageTest.concurrentRetryJoinsTheBatchAndDuplicatePublicationCannotReplaceItsRowCount` ожидал пустую очередь публикации после других тестов. Для теста изолировано хранилище. |
| Целевые проверки после изоляции | 11/11 тестов хранения прошли на API 26 и API 36. APK на API 26 отличался от итогового по SHA-256. Его данные покрытия не включены в 30c. |
| 30b, 09:32 | При выборе устройства через `--serial` задача завершилась с `UnsupportedOperationException`. Для повтора оставлен один тестовый AVD, задан `ANDROID_SERIAL`. |
| 30c, 09:49 | Завершился общий прогон. Все сценарии прошли. Сборку остановили строгая проверка покрытия и lint. |
| 30c, 10:03 | Завершился отдельный E2E. Все 228 маршрутов совпали с матрицей и прошли также в полном прогоне. |

## Итоговая сверка

| Набор | Прошло | Ошибок и падений | Пропущено |
| --- | ---: | ---: | ---: |
| JVM | 560 | 0 | 0 |
| Android 16, API 36 | 594 | 0 | 0 |
| Повтор E2E отдельно, API 36 | 228 | 0 | 0 |

В общем наборе 1 154 теста приложения. В 30c Gradle использовал уже полученные
результаты JVM (`UP-TO-DATE`). В матрице спектрограмм одна строка может ссылаться
на несколько методов. Повторные 228 запусков в сумму не входят.
Контрольные суммы 101 изменённого и нового файла проекта совпали до и после
прогонов, до добавления материалов в `autotests/`.

| Метрика выделенных классов | JVM + Android | Только E2E |
| --- | ---: | ---: |
| Классы | 199 / 199 | 186 / 199 |
| Методы | 2 417 / 2 454 | 2 131 / 2 454 |
| Строки | 19 120 / 19 210 (99,53%) | 15 817 / 19 210 (82,34%) |
| Ветви | 16 148 / 17 655 (91,46%) | 10 695 / 17 655 (60,58%) |

100% E2E относится к прохождению перечисленных маршрутов. Доля покрытого ими
кода показана отдельно. Общие классы приложения (`shared`) содержат также
функции за пределами спектрограмм.

Lint выдал 25 ошибок и 629 предупреждений. При сравнении с `344c157` по
уровню, идентификатору, относительному пути и сообщению различий нет.
Первой ошибкой осталась `MissingConstraints` в `activity_atom_spectra_sensivity.xml:9`.

## Общий прогон 30c, выдержка из g-full30c.log

```text
> Task :app:testDebugUnitTest UP-TO-DATE
> Task :app:lintDebug FAILED
Lint found 25 errors, 629 warnings. First failure:
> Task :app:assembleDebugAndroidTest
> Task :app:connectedDebugAndroidTest
Finished 594 tests on AswfFinal344(AVD) - 16
> Task :app:checkSpectrogramE2E
Spectrogram E2E P0 52/52
Spectrogram E2E P1 160/160
Spectrogram E2E P2 16/16
> Task :app:spectrogramCoverage
> Task :app:spectrogramSharedCoverage
> Task :app:spectrogramCoverageGaps
spectrogram BRANCH 16148/17655
spectrogram LINE 19120/19210
shared BRANCH 795/3327
shared LINE 2345/6558
> Task :app:checkSpectrogramScenarios
Spectrogram scenarios passed 779/779
> Task :app:checkSpectrogramCoverage FAILED
[ant:jacocoReport] Rule violated for bundle app: lines missed count is 90.0, but expected maximum is 0.0
[ant:jacocoReport] Rule violated for bundle app: branches missed count is 1507.0, but expected maximum is 0.0
> Task :app:assembleDebug
BUILD FAILED in 16m 5s
```

## Отдельный E2E 30c, выдержка из g-only30c.log

```text
> Task :app:connectedDebugAndroidTest
Finished 228 tests on AswfFinal344(AVD) - 16
> Task :app:spectrogramE2ECoverage
> Task :app:checkSpectrogramE2E
Spectrogram E2E P0 52/52
Spectrogram E2E P1 160/160
Spectrogram E2E P2 16/16
BUILD SUCCESSFUL in 13m 57s
```

## Дополнительный набор тестов, 29.12.2026

Ветка `aswfv8`, HEAD `ee2ec4f` (включает оптимизацию `SpectrogramRatePlot`).
Незакоммиченные изменения поверх HEAD относятся только к тестам и материалам
отчёта; production-код в рабочем diff не изменялся. В JVM добавлены `SpectrogramUtilityCoverageTest`,
`SpectrogramDataCoverageTest`, `CodecGapTest` и `CodecMutationGapTest`
(тесты кодека обеих версий через `generateAswf8Tests`), расширен
`AtomTxtConverterTest`. В Android добавлены `SpectrogramAndroidCoverageTest`,
`SpectrogramUiCoverageTest` и `SpectrogramMetadataCoverageTest`.
Матрица регрессий обновлена под новые методы.

Найдено замечание, не исправлялось: package-private
`AtomSpectraSpectrogramData.setLimit(int)` не отвергает отрицательный лимит,
после чего `addDelta` удаляет строки до выхода за границы сегментов.
Production-вызовы передают неотрицательные значения; тесты используют
`setLimit(0)`. Недостижимые и зависящие от API ветви перечислены в
[матрице](../docs/spectrogram-tests.md#запуск).

### Общий прогон, API 36 (AVD test36), выдержка из atomspectra-full-final.log

```text
> Task :app:testDebugUnitTest
> Task :app:connectedDebugAndroidTest
Starting 659 tests on test36(AVD) - 16
Finished 659 tests on test36(AVD) - 16
> Task :app:checkSpectrogramE2E
Spectrogram E2E P0 61/61
Spectrogram E2E P1 180/180
Spectrogram E2E P2 17/17
> Task :app:spectrogramCoverage
> Task :app:spectrogramSharedCoverage
> Task :app:spectrogramCoverageGaps
spectrogram BRANCH 16988/18481
spectrogram LINE 19818/19919
shared BRANCH 897/3339
shared LINE 2465/6567
> Task :app:checkSpectrogramScenarios
Spectrogram scenarios passed 830/830
> Task :app:checkSpectrogramCoverage FAILED
[ant:jacocoReport] Rule violated for bundle app: lines missed count is 101.0, but expected maximum is 0.0
[ant:jacocoReport] Rule violated for bundle app: branches missed count is 1493.0, but expected maximum is 0.0
> Task :app:assembleDebug UP-TO-DATE
> Task :app:assembleDebugAndroidTest UP-TO-DATE
> Task :app:lintDebug FAILED
Lint found 25 errors, 629 warnings. First failure:
app/src/main/res/layout/activity_atom_spectra_sensivity.xml:9: Error: MissingConstraints
BUILD FAILED in 23m 47s
```

По JUnit XML: JVM 598/598, Android 659/659, ошибок, падений и пропусков 0.
Сценарии обеих матриц: 830/830, E2E в полном прогоне: 258/258.
JaCoCo: классы 209/209, строки 19 818/19 919 (99,49%), ветви
16 988/18 481 (91,92%). Строгий порог `checkSpectrogramCoverage` ожидаемо
не пройден: 101 строка и 1 493 ветви без покрытия. Lint: 25 ошибок и
629 предупреждений, отличий от прежнего прогона нет. На момент этого
прогона фильтр `scope=spectrogram` в [gaps.tsv](gaps.tsv) содержал
1 184 позиции в 48 исходниках (после повторной проверки ниже — 1 179).
Знаменатели JaCoCo в этом прогоне выросли относительно среза 30c
из-за изменений production-кода после `344c157`.

### Отдельный E2E, API 36, выдержка из atomspectra-e2e-final.log

```text
> Task :app:connectedDebugAndroidTest
Starting 258 tests on test36(AVD) - 16
Finished 258 tests on test36(AVD) - 16
> Task :app:spectrogramE2ECoverage
> Task :app:checkSpectrogramE2E
Spectrogram E2E P0 61/61
Spectrogram E2E P1 180/180
Spectrogram E2E P2 17/17
BUILD SUCCESSFUL in 19m 47s
```

XML отдельного E2E: 258 тестов, ошибок, падений и пропусков 0.

## Повторная проверка после критики, 29.12.2026

Рабочее дерево проверили два независимых критика (тесты и отчётность).
Подтверждено, что production-код в рабочем diff не менялся, а HEAD `ee2ec4f`
включает ранее закоммиченную оптимизацию `SpectrogramRatePlot`. Замечание
о том, что тесты не вызывают `setLimit(0)`, отклонено: вызовы есть в
`SpectrogramDataCoverageTest.java:186,202`.

Исправлено в тестах и отчётах:
- указан фактический HEAD и уточнена атрибуция новых строк матрицы;
- `CodecMutationGapTest` больше не глотает `RuntimeException`, проверяет
  отклонение мутаций заголовка/футера и восстановленное чтение экспорта,
  убрана дублирующая мутация;
- `CodecGapTest` проверяет точную расшифровку JSON-строк и отклонение
  невалидного UTF-8 и слишком длинных имён, фаззинг ловит только ожидаемые
  `IOException`/`JSONException`;
- в `SpectrogramUiCoverageTest` устранена утечка `limit` между тестами
  (`@Before`/`@After`), исправлен точный поиск кнопки всех каналов, добавлены
  проверки отключённой кнопки пустого снимка и значения графика;
- `SpectrogramMetadataCoverageTest` проверяет, что отменённая запись не
  публикует метаданные;
- `SpectrogramAndroidCoverageTest` закрывает API 26 вызовы точности скорости;
- `SpectrogramUtilityCoverageTest` фиксирует локаль форматирования и проверяет
  усечённую строку TXT;
- журнал приведён к LF, убран абсолютный путь, уточнено описание защитных
  ветвей `SpectrogramCatalog`, обновлён `autotests/gaps.tsv`.

После правок:
- полный JVM: 598/598, 0 ошибок/пропусков;
- полный Android connected: 659/659, 0 ошибок/пропусков (22m 45s);
- JaCoCo: строки 19 818/19 919 (99,49%), ветви 16 990/18 481 (91,93%),
  пропусков 101 строка и 1 491 ветвь; shared 2 465/6 567 строк и 898/3 339 ветвей;
- `autotests/gaps.tsv`: 1 179 позиций в 48 исходниках.
- Lint и отдельный E2E не перезапускались: production-код, ресурсы и
  E2E-классы не менялись; ранее lint 25/629, отдельный E2E 258/258.

Остаются ограничения, отмеченные критиками: UI-тесты, как и существующий
набор, используют `WindowInspector` и требуют API 29+; часть coverage-тестов
использует рефлексию для защитных и редких ветвей. В рабочем дереве отдельно
остаются чужие изменения `.agents/...` и неотслеживаемый `.codex-attachments/`
(23 файла); они не относятся к задаче и не изменялись.

## Независимая проверка тестов и интерфейса

29.12.2026, ветка `aswfv8`, рабочее дерево поверх `ee2ec4f`. Проверены семь
новых файлов тестов, дополнение `AtomTxtConverterTest`, генерация тестов v8,
матрицы, JUnit XML и JaCoCo. До повторного запуска в XML было 598 JVM-тестов,
659 Android-тестов и 258 отдельных E2E без пропусков, повторов и ошибок.
Выполнены все методы из 830 строк матрицы. Все 1 179 строк `gaps.tsv`
совпали с JaCoCo XML. В выделенных классах оставались непокрытыми 101 строка
и 1 491 ветвь. Общие классы учтены отдельно (2 465 из 6 567 строк и 898 из
3 339 ветвей).

### Что исправлено

- В `CodecMutationGapTest` прежняя проверка считала ошибку любого из трёх
  режимов чтения признаком повреждения. Контроль с исправным экспортом
  воспроизвёл ложное срабатывание в v7 и v8. Теперь строгий читатель проверяется
  отдельно. Для допустимых вариантов проверяются отсчёты, при изменении
  заголовка обновляется и связанная CRC в футере. При повреждении CRC одного
  слота оба режима чтения live должны вернуть две целые строки.
- В `CodecGapTest` допустимые длины G64 сверяются с перебором вариантов
  кодирования. Проверяются точные массивы, остаточные байты и отказ быстрого
  возобновления для append-only. Случайные повреждения по-прежнему проверяют
  устойчивость парсера и дополняют примеры с известным ответом.
- `SpectrogramDataCoverageTest` различает весь архив и две средние строки
  из четырёх. Проверяет чужой идентификатор записи и восстанавливает границы.
  `SpectrogramUtilityCoverageTest` учитывает размер кучи и возвращает
  исходные параметры памяти.
- В `SpectrogramUiCoverageTest` проверяются подписи времени, знак разности,
  фон, срез и несовместимая сетка. Тест нехватки памяти восстанавливает
  предыдущее состояние. Учтены ограничения API для WindowInspector, точности
  скорости и однострочного поля. Уточнены проверки URI и отсутствия метаданных.
- Для интерфейса расширены `paletteAndScaleCommandsCheckAndPersistExactlyOneChoice`
  и `optionsMenuEnablesRangeAndMapOnlyAfterOpeningLocatedRows`. Проверяются
  Ocean и «Океан», ключ `ocean`, размер и расположение значка, возврат из
  настроек системной кнопкой и нажатием на стрелку.

### После изменений

Оба debug APK собраны. Полный JVM с контрольной записью прошёл 598/598.
На чистом эмуляторе API 36 прошли 29/29 проверок без пропусков. Из них
24 метода составляют три новых Android-класса, 5/5 выбранных E2E охватывают
меню, палитру, поворот и настройки. На ширине 360 dp дополнительно проверен
вид шапки. Lint завершился с прежними 25 ошибками и 629 предупреждениями.
У предупреждения Overdraw на экране настроек изменилось имя темы.

Полный Android, все 258 E2E и объединённое покрытие после этих изменений
не измерялись. Числа полного прогона и `gaps.tsv` выше относятся к исходному
срезу. Для свежего отчёта выполнить [оба запуска](README.md#как-повторить).

## Полный прогон 30 декабря 2026 года

Ветка `aswfv8`, рабочее дерево поверх `ee2ec4f`. Использован отдельный
эмулятор test36, Android 16 (API 36), 1080 × 2400, 420 dpi, без настроенной
рабочей папки. Для JVM задана контрольная запись ASWF v7 от 14 декабря.
Время московское. Команды приведены в [README](README.md#как-повторить).

Первый запуск с 00:04 до 00:26 занял 22 мин 40 с. JVM прошёл 598/598.
На Android прошли 658/659, пропусков не было. В сценарии
`SpectrogramEndToEndTest.recordingSettingsRoundTripThroughTheMenuAndKeepTheArchive`
истекло время ожидания кнопки возврата. Тест искал `ImageButton` внутри
`Toolbar`. После смены шапки нажатие обрабатывает элемент `spgSettingsUp`.
Тест теперь нажимает его по идентификатору и по-прежнему проверяет возврат
к открытому архиву с исходным числом строк. После правки отдельно прошёл 1/1.
Код приложения между запусками не менялся.

Повторный полный запуск с 00:27 до 00:45 занял 17 мин 47 с. Данные неудачной
попытки и одиночной проверки в покрытие не включались.

| Проверка | Результат |
| --- | --- |
| JUnit XML | JVM 598/598, Android 659/659. Ошибок, пропусков и повторяющихся имён методов нет |
| Матрица регрессий | 830/830 строк, 1 251 уникальный метод |
| E2E в полном наборе | P0 61/61, P1 180/180, P2 17/17 |
| Спектрограммы, JVM и Android | Классы 209/209, строки 19 818/19 920 (99,49%), ветви 16 992/18 481 (91,94%) |
| Общие классы приложения | 32/45 классов, 2 466/6 567 строк (37,55%), 900/3 339 ветвей (26,95%) |
| Строгий порог JaCoCo | Не пройден. Пропущены 102 строки и 1 489 ветвей при допустимом числе 0 |
| Lint | 25 ошибок и 629 предупреждений. Первое нарушение — MissingConstraints в `activity_atom_spectra_sensivity.xml:9` |

Gradle завершился с ошибками задач `checkSpectrogramCoverage` и `lintDebug`.
Обе задачи сборки APK и проверки сценариев завершились успешно. При сравнении
lint с предыдущим отчётом изменилось только имя темы в тексте Overdraw экрана настроек.

По сравнению с 29 декабря число выполненных строк сохранилось, а общее
число строк выросло на одну. Две строки прежнего обработчика `android.R.id.home`
в `AtomSpectraSpectrogramSettings.java:102–103` больше не выполняются при
нажатии новой стрелки. Строка 80 в `SpectrogramDirect.java` теперь выполнена.
Покрыто на две ветви больше при том же знаменателе. В [gaps.tsv](gaps.tsv)
сохранены 1 187 позиций из 48 исходников. Для каждой позиции проверены номер
строки и счётчики из XML. В отчёт входят только строки с `scope=spectrogram`.

### Отдельный E2E

С 00:45 до 00:59 за 14 мин 33 с прошли все 258 сценариев. По приоритетам
получены те же результаты, что и в полном запуске. Набор методов в JUnit XML
точно совпал с [матрицей E2E](../docs/spectrogram-e2e.md). Ошибок, пропусков,
повторов и лишних методов нет. Задача `checkSpectrogramE2E` завершилась успешно.

| JaCoCo только для E2E | Выполнено | Доля | Пропущено |
| --- | ---: | ---: | ---: |
| Классы | 194 / 209 | 92,82% | 15 |
| Строки | 16 428 / 19 920 | 82,47% | 3 492 |
| Ветви | 11 351 / 18 481 | 61,42% | 7 130 |

Сверены контрольные суммы 470 входных файлов и контрольной записи до и после
двух запусков. Изменений нет. В обоих отчётах совпадают имена и байткод
240 файлов классов. Счётчик JaCoCo учитывает 209 классов с исполняемым кодом.
Для полного отчёта использованы один JVM-файл `.exec` и один Android-файл
`.ec`. Отдельный отчёт использует только свой `.ec` из `app/build/spectrogramE2E/`.
