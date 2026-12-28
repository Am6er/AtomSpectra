# Журнал проверки спектрограмм

28.12.2026, время московское. Ветка `aswfv8`, исходная ревизия `344c157`.
В журнал включены выдержки из Gradle и сверка результатов JUnit XML и JaCoCo.
Состояние и порядок продолжения работы описаны в [README](README.md).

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
