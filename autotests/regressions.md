# Регрессии с воспроизведением до исправления

Срез от 28.12.2026. Здесь собраны 84 метода, для которых сохранилось подтверждение сбоя
до исправления и успешного результата после него. Один дефект может относиться к
нескольким тестам, в том числе к обеим версиям ASWF. Ожидаемые результаты приведены
в [матрице регрессий](../docs/spectrogram-tests.md) и [маршрутах E2E](../docs/spectrogram-e2e.md).
30.12.2026 [повторная проверка](journal.md#полный-прогон-30-декабря-2026-года)
подтвердила 84/84 метода по JUnit XML. В полном прогоне прошли 17 тестов JVM
и 67 Android-тестов. Все 39 сквозных сценариев из этого списка также прошли
в отдельном запуске E2E. Состав исторического списка сохранён.

## Дополнения к f7596de от 30 декабря

Ниже приведены исходные сбои и проверки после исправлений. В исторические
84 метода они не входят.

| Что воспроизводилось | Регрессия |
| --- | --- |
| Отрицательный лимит принимался, а следующая вставка удаляла строки за границами окна. Теперь отказ происходит до изменения данных. | `SpectrogramModelBoundaryTest.negativeLimitIsRejectedWithoutChangingTheCurrentWindow` |
| При слиянии в полной очереди приращение на единицу выше uint32 уничтожало ранее принятый кадр. Файл содержал 7 строк вместо 8. | `SpectrogramQueueRegressionTest.fullQueuePreservesLastRepresentableMergedDeltaOnOverflow` |
| При интервале 4 с проверка от соседнего кадра оставляла в хвосте 2 с вместо 3 с. Проверяются оба канала, длительность и время подтверждения. | `SpectrogramQueueRegressionTest.fullQueueChecksMergedCountsFromStartOfUnfinishedInterval` |
| После включения разделения уже на следующие сутки граница части сдвигалась на секунду. Во второй части оставалось 3 отсчёта вместо 4. | `SpectrogramQueueRegressionTest.enablingMidnightSplitAfterDayChangePreservesLastQueuedInterval` |
| При занятой блокировке приложение удаляло пустой документ другого писателя до его первой записи. Проверяется доступность записанного затем байта. | `SpectrogramPublicationRetryTest.livePublicationLeavesLockedEmptyDocumentWithItsOwner` |
| Отказ в режиме rw приводил к тому же удалению. Блокировки одного только чтения было недостаточно, когда провайдер возвращал отдельный пустой снимок. Проверены оба вида чтения. | `SpectrogramPublicationRetryTest.refusedReadWriteDoesNotDeleteLockedSequentialDestination` |

### Изоляция тестов кэша

В общем JVM-процессе свободная память могла пересечь порог 32 МиБ прямо
во время упреждающего чтения. В строке 768 тест получал 24 вместо 16.
При `-Xmx128m` включался другой профиль из-за ограничения кучи. Три метода
теперь задают оба входа расчёта бюджета, сохраняя проверки счётчиков, отмены,
очистки, параллельного чтения и явного сигнала дефицита памяти.

- `SpectrogramWindowLoaderTest.readAheadLoadsBothEdgesAndTheIncompleteLastBlock`
- `SpectrogramWindowLoaderTest.bypassStreamsAllChannelsHonorsCancellationAndClearsCache`
- `SpectrogramWindowLoaderTest.overlappingReadsCannotExchangeBlocksAcrossClearAtSameKey`

Новый `SpectrogramWindowLoaderTest.cacheBudgetHonorsMemoryThresholdAndExplicitPressureIndependently`
проверяет обе стороны порогов 32 и 192 МиБ, отключение и восстановление кэша.

## Android (28)

| Что происходило до исправления | Прошедший тест |
| --- | --- |
| Очистка удаляла подменённую локальную запись после проверки старого файла той же длины и даты. | `SpectrogramStorageTest.sameSizeReplacementDuringSafVerificationCannotBeDeletedByOldReceipt` |
| Изменённый во время чтения SAF локальный файл удалялся без повторной проверки. | `SpectrogramStorageTest.privateWriteDuringSafVerificationPreservesBothVersionsForRetry` |
| При смене подтверждения публикации в локальное хранилище попадала устаревшая копия. | `SpectrogramStorageTest.replacedReceiptDuringSafRestoreRejectsStaleBytesAndLoadsCurrentCopy` |
| Промежуточная правка допускала прокрутку времени при параллельном переносе двух пальцев с оси энергии. | `SpectrogramNavigationTest.continuedTimePinchUsesThePendingSourcePointBeyondTheDisplayedPage` |
| При подмене файла с прежними счётчиками и другой калибровкой рекордер открывал запись. | `SpectrogramRecordingRegressionTest.resumeRejectsStagedRowWithDifferentCalibrationAndMatchingCounters` |
| Увеличение одноканального спектра давало нулевую ширину. | `SpectrogramRenderingRegressionTest.singleChannelComparisonRetainsARealWidthAfterLargePinch` |
| На сетке из 1000 каналов округление смещало крайний канал после восстановления. | `SpectrogramRenderingRegressionTest.nonBinaryChannelGridRestoresFirstAndLastProbeWithoutRoundingOutwards` |
| Первый обратный сдвиг от скрытого третьего канала не менял график. | `SpectrogramRenderingRegressionTest.hiddenThirdChannelDoesNotAbsorbTheFirstBackwardPan` |
| После отмены строка фона менялась с 50 на 65. | `SpectrogramRenderingRegressionTest.cancelledLiveGripRestoresBothSelectionsAndAllowsAnotherDrag` |
| Второй палец оставлял неверную границу фона, а движение сбрасывало диапазон энергии. | `SpectrogramRenderingRegressionTest.secondFingerAbortsLiveGripWithoutLeavingAPreview` |
| При отпускании без промежуточного события граница оставалась на строке 50 вместо 65. | `SpectrogramRenderingRegressionTest.liveGripUsesReleasePositionEvenWithoutMove` |
| Дрожание пальца на один пиксель сдвигало границу со строки 110 на 112. | `SpectrogramRenderingRegressionTest.liveGripIgnoresJitterInsideItsHitRadius` |
| Старый жест сдвигал границу новой записи со строки 118 на 95 и сбрасывал запрос энергии. | `SpectrogramRenderingRegressionTest.liveGripCannotCommitIntoAnotherRecording` |
| При отказе очереди восстановления у занятого имени появлялся второй владелец. | `SpectrogramInterruptedPublicationTest.failedPromptRestoreKeepsTheRecoveryJournalAndAllBytesForRetry` |
| При неудачном откате каталога появлялся лишний ключ, и результат рестарта зависел от порядка ключей. | `SpectrogramInterruptedPublicationTest.failedCatalogUndoKeepsTheStagedCopyUntilTheNextColdStart` |
| После перетаскивания в исходную точку открывалась подпись канала. | `SpectrogramRenderingRegressionTest.previewDragReturningToItsOriginDoesNotProduceAProbeTap` |
| Касание с дрожанием пальца сдвигало начальный канал с 2048 на 2032. | `SpectrogramRenderingRegressionTest.previewTapWithinSlopDoesNotPanBeforeReportingTheChannel` |
| Разность −0,0005 имп/с округлялась до отрицательного нуля. | `SpectrogramRenderingRegressionTest.previewDistinguishesSmallNegativeRatesFromZeroInTheDifferenceProbe` |
| Перетаскивание пропускало движение с канала 256 до 128, если последняя координата приходила при отпускании. | `SpectrogramRenderingRegressionTest.previewPanUsesReleaseBeyondSlopEvenWithoutALargeMoveEvent` |
| После возврата пальца при отпускании ось оставалась на канале 128 вместо 256. | `SpectrogramRenderingRegressionTest.previewPanReturningOnlyOnReleaseRestoresTheAxisWithoutOpeningAProbe` |
| Каталог переключался на другую копию до обнаружения неверной последовательности строк. | `SpectrogramRecordingRegressionTest.resumeRejectsReplacedTailBeforeCommittingItsSequenceToTheSeries` |
| Удавалось продолжить запись при изменившихся счётчиках. | `SpectrogramRecordingRegressionTest.resumeRejectsChangedCountersEvenWithTheSameDeviceAndSequence` |
| Запись продолжалась на копии другого прибора. | `SpectrogramRecordingRegressionTest.resumeRejectsAnotherDevicesCopyEvenWhenAllCountersMatch` |
| Замена одной строки двумя при совпадении общих счётчиков оставалась незамеченной. | `SpectrogramRecordingRegressionTest.resumeRejectsAReplacementWithTheSameTotalsButDifferentRowCount` |
| После смены каталога продолжение обрывалось при исчезновении оригинала. | `SpectrogramRecordingRegressionTest.resumeUsesTheVerifiedCopyForConfirmationIfTheOriginalBecomesUnavailable` |
| Восстановление с разрывом принимало последнюю часть другого прибора. | `SpectrogramStorageTest.preparingAGapRefusesAForeignTailBeforeReplacingTheView` |
| Предыдущая часть другого прибора попадала в историю. | `SpectrogramStorageTest.preparingAResumeRefusesAForeignEarlierPartAndPreservesTheStage` |
| При повторном открытии файла начальная страница принимала чужую часть с тем же числом строк. | `SpectrogramStorageTest.initialResumeWindowRejectsAReplacedPartEvenAtTheSameLengthInRows` |

## E2E P0 (4)

| Что происходило до исправления | Прошедший тест |
| --- | --- |
| После обрыва записи с недопустимым числом насыщенных каналов приложение предлагало восстановление копии. | `SpectrogramRecoveryUiTest.tornLiveSaturationCannotOfferRepairAfterHomeRecreation` |
| Сбой проверки после открытия настроек не показывал кнопку повторного сохранения. | `SpectrogramEndToEndTest.delayedCleanupFailureOffersRetryInAlreadyOpenSettingsAndKeepsBothRecordings` |
| При обрыве поля погрешности без положительной дозы повреждённая запись подменяла открытый спектр. | `SpectrogramEndToEndTest.tornV8DoseErrorWithoutDoseCannotReplaceTheVisibleSpectrum` |
| Вместо строки 20 начало выделения оставалось на строке 30. | `SpectrogramEndToEndTest.heldPlotSelectsRowsAndQuickHandleReleasesReachTheExportedSpectrum` |

## E2E P1 (33)

| Что происходило до исправления | Прошедший тест |
| --- | --- |
| Кнопка повтора была доступна во время первичной проверки записи. | `SpectrogramEndToEndTest.settingsOfferRetryOnlyAfterInFlightVerificationFails` |
| После пересоздания экрана можно было запустить второй повтор до завершения первого. | `SpectrogramEndToEndTest.recreatingSettingsDuringSlowRetryDoesNotStartAnotherBatch` |
| Замена поднятого пальца без движения вызывала лишнее масштабирование. | `SpectrogramEndToEndTest.replacingALiftedFingerDuringOverviewCannotInventAnotherTimeZoom` |
| Приложение пропускало прокрутку при отпускании. Дополнительная проверка также выявила приостановку автоконтраста в промежуточной правке. | `SpectrogramEndToEndTest.dragFirstDetectedOnReleaseInterruptsPendingPinchOverview` |
| Второе касание на графике отменяло выбор оси энергии и меняло масштаб времени. | `SpectrogramEndToEndTest.energyAxisChosenAtDownSurvivesMovingOntoPendingOverview` |
| При ожидании обзора последнее движение меняло уже выбранную ось масштабирования. | `SpectrogramEndToEndTest.horizontalPinchOnPendingOverviewStaysHorizontalAfterLargerVerticalMotion` |
| Отмена обзора сбрасывала высоту групп. Прокрутка с 424-й строки открывала 356-ю вместо следующих строк. | `SpectrogramEndToEndTest.diagonalDragCancelsOverviewAtTouchSlopAndKeepsTheTimeBin` |
| После повторного чтения файла список показывал старую дату и неверный порядок. | `SpectrogramEndToEndTest.metadataRetryUpdatesTheVisibleDateAndSortBeforeOpeningTheSelectedRecording` |
| После переименования выбранного документа открытое окно сведений показывало старое имя. | `SpectrogramEndToEndTest.providerRenameUpdatesOpenDetailsAndPreservesCheckedDocumentAcrossRotation` |
| При переименовании во время нажатия данные о выборе сохраняли старое имя. | `SpectrogramEndToEndTest.providerRenamesDocumentUnderFingerBeforeSelectionIsCommitted` |
| Один импульс за час отображался как 0,000 имп/с на графике и в описании для доступности. | `SpectrogramEndToEndTest.driftGraphPreservesOneCountPerHourThroughRotationAndComparison` |
| Замена пальца без движения меняла набор видимых каналов. | `SpectrogramEndToEndTest.stationaryFingerReplacementKeepsComparisonChannelsAndNextPinchWorks` |
| После замены пальца изменялась вертикальная шкала сравнения. | `SpectrogramEndToEndTest.stationaryFingerReplacementKeepsComparisonRateScaleAndNextPinchWorks` |
| Последняя горизонтальная координата первого пальца не влияла на увеличение. | `SpectrogramEndToEndTest.comparisonPinchUsesFinalHorizontalDistanceWhenFirstFingerLifts` |
| Последняя вертикальная координата второго пальца не влияла на увеличение. | `SpectrogramEndToEndTest.comparisonPinchUsesFinalVerticalDistanceWhenSecondFingerLifts` |
| После поворота левая граница сдвигалась с 478,5 до 480 кэВ. | `SpectrogramEndToEndTest.comparisonKeepsBothProbedEdgeChannelsAfterZoomPanAndRotation` |
| При максимальном увеличении сдвиг на один канал переставал работать. | `SpectrogramEndToEndTest.twoChannelComparisonPansOneChannelAtMaximumZoomBeforeAndAfterRotation` |
| При увеличении в окне оставался только скрытый канал переполнения. | `SpectrogramEndToEndTest.twoChannelComparisonNeverZoomsIntoOnlyTheHiddenOverflowChannel` |
| При 0,0003 и 0,0001 имп/с заголовок сравнения показывал два нуля. | `SpectrogramEndToEndTest.rareRatesInComparisonHeadersMatchProbesInAllFourModes` |
| На сгруппированном графике вместо сообщения об изменении записи показывалась внутренняя ошибка bad scan range. | `SpectrogramEndToEndTest.groupedBandRejectsMissingLastRawRowAndRebuildsThePartialGroup` |
| Для 24 импульсов за 48 000 секунд график и маркер показывали 0 имп/с. | `SpectrogramEndToEndTest.rareCountsRemainVisibleInBothPreviewAndExpandedProbe` |
| После поворота закрылось окно сведений об источнике и имени копии TXT. | `SpectrogramEndToEndTest.pickerDetailsStayOpenAcrossRotationAndTrackNewTxtNameConflicts` |
| При потере папки после пересоздания прежнее окно перекрывало другую папку. | `SpectrogramEndToEndTest.lostFolderDuringPickerRestoreCannotResurrectAnOldDialogOverTheNewTree` |
| Ось энергии сдвинулась со 115 до 136 пикселей при дрожании пальца. | `SpectrogramEndToEndTest.energyAxisTapWithJitterKeepsTheExactRequestUntilARealDrag` |
| Вместо сохранения смещения 840 пикселей окно времени сдвигалось до 861. | `SpectrogramEndToEndTest.timeAxisTapAndCancellationStayStillBelowTouchSlop` |
| После отпускания оставалось смещение 630 вместо 696 пикселей. | `SpectrogramEndToEndTest.energyDragUsesTheReleasePositionEvenWhenAndroidCoalescesMoves` |
| При отпускании без промежуточного движения график оставался на 20 вместо 27. | `SpectrogramEndToEndTest.releaseInsideThePlotCanPanWithoutOpeningAProbeOrStartingADoubleTap` |
| Ширина после второго касания менялась с 379 на 570 пикселей. | `SpectrogramEndToEndTest.secondTouchOnChartDividerCancelsAnUncommittedResize` |
| Диагональное движение не сдвигало окно с 630 до 649 пикселей. | `SpectrogramEndToEndTest.diagonalReleaseBeyondTouchSlopScrollsAlongTheDominantAxis` |
| Отмена оставляла нижнюю границу 40,14 вместо 10,50. | `SpectrogramEndToEndTest.cancellingAColorDragRestoresBothDraftFieldsAndTheLivePreview` |
| Второй палец отключал автоматический диапазон. | `SpectrogramEndToEndTest.replacingAStationaryColorHandleFingerCannotTurnOffAutomaticRange` |
| Шкала теряла конечную позицию при отпускании. | `SpectrogramEndToEndTest.colorLimitUsesTheReleasePointWithoutIntermediateMoves` |
| После поворота редактор показывал 32,58 вместо 10,50. | `SpectrogramEndToEndTest.rotationDuringColorDragKeepsTheDraftThatPrecededTheTouch` |

## E2E P2 (2)

| Что происходило до исправления | Прошедший тест |
| --- | --- |
| После очистки кэша запоздалая запись заголовка заново создавала базу. | `SpectrogramEndToEndTest.clearingMetadataWhileAHeaderIsPendingKeepsDatabaseDeletedUntilNextOpen` |
| После пересоздания пропадало окно выбора сортировки. | `SpectrogramEndToEndTest.pickerSortDialogRestoresTheCheckedOrderWithoutOpeningFileDetails` |

## JVM (17)

| Что происходило до исправления | Прошедший тест |
| --- | --- |
| В v8 незавершённое измерение пропускало проверку обязательного предыдущего поля или длительности. | `aswf8.CodecRecoveryBoundaryTest.tornMeasurementTagCannotSupplyItsMissingPredecessorOrDurationLater` |
| Нативная запись допускала начало поля 6, зарезервированного для ASWF6. | `aswf.CodecRecoveryBoundaryTest.tornNativeRowCannotStartTheLegacyOnlyFieldEvenWithoutItsValue` |
| Нативная запись допускала начало поля 6, зарезервированного для ASWF6. | `aswf8.CodecRecoveryBoundaryTest.tornNativeRowCannotStartTheLegacyOnlyFieldEvenWithoutItsValue` |
| Хвост ASWF6 считался пригодным для ремонта, когда обязательные поля не помещались в строке. | `aswf.CodecRecoveryBoundaryTest.tornLegacyRowMustReserveBothFieldsBeforeTheFirstTagArrives` |
| Хвост ASWF6 считался пригодным для ремонта, когда обязательные поля не помещались в строке. | `aswf8.CodecRecoveryBoundaryTest.tornLegacyRowMustReserveBothFieldsBeforeTheFirstTagArrives` |
| Восстановление обрезало бы строку с невозможным числом насыщенных каналов или неверным началом CRC. | `aswf.CodecRecoveryBoundaryTest.liveRecoveryRefusesImpossibleTornFlagsOrCrcIncludingAfterBlockState` |
| Восстановление обрезало бы строку с невозможным числом насыщенных каналов или неверным началом CRC. | `aswf8.CodecRecoveryBoundaryTest.liveRecoveryRefusesImpossibleTornFlagsOrCrcIncludingAfterBlockState` |
| При собственной сетке не проверялась доступная часть CRC оборванной строки. | `aswf.CodecRecoveryBoundaryTest.liveRecoveryPreservesValidInlineGridPrefixesWithDifferentChannelCount` |
| При собственной сетке не проверялась доступная часть CRC оборванной строки. | `aswf8.CodecRecoveryBoundaryTest.liveRecoveryPreservesValidInlineGridPrefixesWithDifferentChannelCount` |
| При восстановлении пропускалась проверка сетки и границы насыщения. | `aswf.CodecRecoveryBoundaryTest.liveRecoveryUsesTheDeclaredGridForTornPayloadAndSaturationBounds` |
| При восстановлении пропускалась проверка сетки и границы насыщения. | `aswf8.CodecRecoveryBoundaryTest.liveRecoveryUsesTheDeclaredGridForTornPayloadAndSaturationBounds` |
| Строка не оставляла места для встроенной сетки либо объявляла несовместимое число каналов. | `aswf.CodecRecoveryBoundaryTest.liveInlineRowMustLeaveRoomForTheGridEvenBeforeItsValueArrives` |
| Строка не оставляла места для встроенной сетки либо объявляла несовместимое число каналов. | `aswf8.CodecRecoveryBoundaryTest.liveInlineRowMustLeaveRoomForTheGridEvenBeforeItsValueArrives` |
| Встроенная сетка не проверялась до чтения всего тела строки. | `aswf.CodecRecoveryBoundaryTest.liveInlineFieldChecksPrefixCalibrationAndEarlierFlagsBeforeTheLastTag` |
| Встроенная сетка не проверялась до чтения всего тела строки. | `aswf8.CodecRecoveryBoundaryTest.liveInlineFieldChecksPrefixCalibrationAndEarlierFlagsBeforeTheLastTag` |
| При совпадении шкалы заголовка и последней строки приложение принимало несовместимую калибровку предыдущей строки. | `SpectrogramRecoveryTest.resumeChecksEveryRowsCalibrationEvenWhenTheLastGridMatches` |
| Строка без коэффициентов считалась совместимой с калибровкой прибора. | `SpectrogramRecoveryTest.resumeRequiresAnEnergyScaleForEveryRow` |

## Дополнения к b9712d5 от 30 декабря

Следующие проверки воспроизводили отказ до соответствующей правки и прошли
после неё. Уточнения и варианты сценариев приведены в общей матрице.

| Наблюдаемый сбой | Метод после исправления |
| --- | --- |
| Отказ регистрации прямой записи оставлял в памяти ссылку на пустой файл для восстановления. | `SpectrogramRecordingRegressionTest.failedDirectRegistrationLeavesNoPhantomInterruptedRecording` |
| При отказе сохранить происхождение файла резервная запись получала лишний суффикс имени. | `SpectrogramRecordingRegressionTest.failedDirectNameReservationDoesNotRenamePrivateFallback` |
| Завершённый файл попадал в результат перечисления, если журнал закрывался между снимком ключей и проверкой файла. | `SpectrogramRecordingRegressionTest.closingJournalDuringEnumerationDoesNotOfferFinishedFileForRecovery` |
| При выдаче дескриптора дозаписи провайдер перемещал пустой файл и возвращал по прежнему URI другой документ. Очистка удаляла документ с данными. | `SpectrogramStorageTest.cleanupOfMovedPlaceholderPreservesNewDocumentAtSameUri` |
| Первая правка очистки открывала контрольный дескриптор уже под блокировкой. При отказе провайдера читать заблокированный файл заготовка сохранялась. | `SpectrogramStorageTest.cleanupOpensProviderReadersBeforeTakingExclusiveLock` |
| Завершённая запись при отказе регистрации продолжения получала признак прерванной. Исходные байты, снятие ложного признака и успешное повторное продолжение проверяются вместе. | `SpectrogramDirectTest.failedContinuationRegistrationDoesNotReopenCompletedJournal` |
| При отсутствии идентификатора с обеих сторон совпадение счётчиков позволяло пройти проверку совместимости. Дополнительно проверяются пустой идентификатор, экспорт и чужой источник. | `SpectrogramRecoveryTest.matchingCountersCannotSubstituteForNativeRecordingIdentity` |
| Очистка в старом диалоге интервала снимала выделение нового архива. Проверяются также рисование, применение, переход и показ всего файла. | `SpectrogramScreenTest.staleIntervalActionsLeaveReplacementSelectionIntact` |
| Повторный выбор тех же строк в другом архиве с тем же идентификатором серии возвращал прежний фон. Проверяются новые отсчёты и время после смены файла, затем поворот. | `SpectrogramScreenTest.replacementWithSameSeriesIdRecomputesDifferenceFromNewBackground` |

Для SAF повторное открытие проверяет подмену до получения контрольного
дескриптора. Провайдер не предоставляет атомарную операцию удаления по
совпадению inode. Замену между последней проверкой и удалением исключить нельзя.

Поведение при устаревшем подтверждении закрытия экрана сохранено по
`SpectrogramSessionTest.staleCloseConfirmationDoesNotClearArchiveReplacedWhileSheetWasOpen`.
Подтверждение закрывает экран, новый архив остаётся доступен. Для пункта
закрытия завершённых частей действует отдельное правило. Устаревший пункт
игнорируется, открытый экран сохраняется.

### Гонка в проверке повторной публикации

В первом полном прогоне `SpectrogramInterruptedPublicationTest.retryWhilePublicationFinishingSkipsQueueAndKeepsOriginalIntact`
получил `ENOENT` при чтении исходника после фиксации квитанции. К этому моменту
приложение уже вправе освободить рабочую копию без читателей. Тест теперь
вызывает `beginExport` до публикации и `endExport` в блоке `finally`, как
соседние сценарии чтения. Сверка байтов обеих копий, содержимого исходного
ASWF, квитанции, состояния очереди и числа документов сохранена.
Проверку освобождения файла после ухода последнего читателя отдельно выполняет
`SpectrogramStorageTest.readerArrivingDuringSafVerificationDefersCleanupUntilItsLeaseCloses`.
