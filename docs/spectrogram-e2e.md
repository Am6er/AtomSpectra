# Сквозные сценарии спектрограмм

Для каждого маршрута задан наблюдаемый результат и метод Android-теста.
Маршруты проходят через несколько компонентов приложения. Источник данных
может быть синтетическим, а хранилище предоставляет тестовый DocumentsProvider.
В тестах сервиса используются имитаторы прибора. Отдельные проверки методов,
моделей, отрисовки Canvas и кодека входят в [общую матрицу](spectrogram-tests.md).
Ограничения эмулятора и проверка принудительного завершения процесса описаны там же.

Запускайте на отдельном чистом эмуляторе API 29+ без настроенной рабочей папки.
Перед запуском проверьте список устройств.

```powershell
adb devices -l
.\gradlew.bat -PspectrogramE2E :app:checkSpectrogramE2E
```

Команда запускает целиком классы `Spectrogram*EndToEndTest`, `SpectrogramRecoveryUiTest`
и `SpectrogramStartupTest`. Проверка обнаруживает методы этих классов, забытые в таблице.
Из смешанных наборов берутся только перечисленные методы. Для каждого приоритета проверяется
отношение пройденных маршрутов к числу маршрутов в таблице. Любая ошибка,
пропущенный метод или отсутствие результата останавливают проверку.
Отдельный отчёт JaCoCo в `app/build/spectrogramE2E/reports/jacoco/spectrogramE2ECoverage/`
измеряет строки и ветви, которые выполняются при таком запуске. Долю пройденных
маршрутов и покрытие кода проверяйте раздельно. При добавлении пользовательского
сценария внесите его сюда и в общую матрицу.

| Приоритет | Маршрут и результат | Тест |
| --- | --- | --- |
| P0 | При старте два открытых файла остаются в ленте. Закрытие завершённых частей сохраняет новую запись с правильными дельтами | SpectrogramSessionTest.startKeepsOpenedFilesSeparateFromNewRecording |
| P1 | При старте и после паузы видны полоса прогресса и один обратный отсчёт по времени прибора. После пересоздания экрана показания сохраняются, при появлении первой строки индикатор исчезает | SpectrogramSessionTest.firstRowCountsDeviceSecondsAndSurvivesRecreation |
| P1 | В уведомлении видны скорость счёта, время и число строк. Время сохранения появляется только при ошибке записи | SpectrogramSessionTest.notificationShowsSavingTimeOnlyAfterWriteFailure |
| P1 | После паузы уведомление показывает мощность дозы только после нового расчёта | SpectrogramSessionTest.pausedDoseIsHiddenUntilNewIntegrationCompletes |
| P0 | Три кратких потери USB при прямой записи в рабочую папку сохраняют один файл, все импульсы и время накопления | SpectrogramSessionTest.repeatedUsbRecoveryKeepsSingleDirectRecording |
| P0 | Тихое восстановление не дублирует повторный снимок и сохраняет прирост в том же файле | SpectrogramSessionTest.silentRecoveryWithGrowingCountersKeepsOneFileAndEveryDelta |
| P0 | После сброса времени и счётчиков в период восстановления следующая часть начинается с новой базы | SpectrogramSessionTest.silentRecoveryWithResetStartsNewBaseline |
| P0 | После приостановки прибор продолжает сбор без второй команды запуска, запись идёт в новую часть | SpectrogramSessionTest.disconnectedCollectorReturnsWithoutASecondStartOrDoubleCounting |
| P0 | После приостановки остановленный прибор получает одну команду запуска, предыдущий файл и данные сохраняются | SpectrogramSessionTest.disconnectedIdleDeviceRestartsOnceAndKeepsTheRecordedPrefix |
| P0 | Полный выход из меню во время записи после подтверждения закрывает экран, завершает запись и снимает уведомление службы без повторного появления | SpectrogramStartupTest.exitCompletelyWhileRecordingRemovesTheServiceNotification |
| P0 | Повторный запуск во время закрытия записи дожидается новой службы с работающей очередью ввода | SpectrogramStartupTest.immediateRelaunchWaitsForClosingRecorderAndBindsFreshService |
| P1 | При обновлении недоступный TXT снимается с выбора, оставшийся ASWF можно открыть | SpectrogramMetadataCacheTest.unreadableCheckedTextDoesNotBlockTheRemainingSelection |
| P1 | В одной папке два TXT с одинаковым началом FORMAT 3. Список скрывает одиночный спектр и открывает спектрограмму с одной временной строкой | SpectrogramEndToEndTest.pickerHidesNativeSpectrumButKeepsLegacyRecordingWithSameHeader |
| P1 | Пока чтение очередного TXT задержано, видна первая подтверждённая спектрограмма и работает поиск по остальным проверенным TXT | SpectrogramEndToEndTest.pickerShowsFirstVerifiedTextBeforeSlowNextDocument |
| P1 | На коротком файле разведение пальцев при ×1 увеличивает высоту исходных строк и сохраняет строку под пальцами | SpectrogramEndToEndTest.shortFileStretchesWithoutRegroupingRawRows |
| P1 | На длинном файле при ×1 строки увеличиваются во время жеста и после него. Экспорт выделения сохраняет каналы, время и калибровку | SpectrogramEndToEndTest.longFileStretchesBeyondDetailAndExportsOriginalRows |
| P1 | После выбора узкого интервала и сжатия до обычной высоты на длинной записи можно снова растянуть исходные строки | SpectrogramEndToEndTest.longFileCanStretchAgainAfterIntervalReturnsToNativePitch |
| P1 | Повторный щипок на пустом месте над записью сохраняет положение первой строки в предпросмотре и после загрузки страницы | SpectrogramEndToEndTest.pinchAboveRecordingKeepsNearestEdgeThroughPreviewAndRelease |
| P1 | Когда все 1200 строк видны, щипок меняет группировку с ×4 на ×8, сохраняя оба конца записи | SpectrogramEndToEndTest.fullOverviewCanBeCompressedBeyondFitByPinch |
| P1 | После выбора ×16 в меню можно развести пальцы до ×8 и свести обратно до ×16 | SpectrogramEndToEndTest.manualCoarseGroupingIsReachableAgainWithFingers |
| P1 | При сжатии от ×750 000 группировка ограничивается миллионом строк, в меню показан тот же предел | SpectrogramEndToEndTest.pinchAndMenuShareTheMillionRowLimit |
| P1 | При увеличении длинной живой записи остаётся одна исходная строка в группе, её высота растёт с сохранением фокуса | SpectrogramZoomTest.longLivePinchStretchesRawRowsAtTheTail |
| P1 | На короткой живой записи сжатие возвращает обычную высоту и затем увеличивает группировку. Обратный жест раскрывает группы до ×1 | SpectrogramZoomTest.shortLivePinchGroupsOnlyAfterReturningToNativePitch |
| P1 | После группировки через меню жест раскрывает исходные строки до растяжения. Новая строка сохраняет масштаб | SpectrogramZoomTest.manualGroupingLeavesRoomForIncomingRowsAtNativePitch |
| P1 | При зуме с центром на паузе её границы и высота сохраняются при перерисовке и поступлении новых строк | SpectrogramZoomTest.livePinchOnPauseKeepsBothEdgesThroughRepaint |
| P1 | После растяжения до загрузки ×1 и обратного жеста на готовой странице видны все 300 строк и часть следующей. Дальнейшее сжатие группирует строки попарно | SpectrogramEndToEndTest.reverseAfterPendingSpreadRestoresEvenAPartialBottomLine |
| P2 | При нажатии на палитру, шкалу, значения ячеек и разовую подгонку нет сплошной жёлтой заливки. Выбранная палитра применяется | SpectrogramEndToEndTest.pressedDisplayChoicesDoNotFlashYellowBehindText |
| P0 | Отложенная проверка обнаруживает замену файла при открытых настройках. Повтор доступен сразу, обе записи сохраняются и новый спектр открывается | SpectrogramEndToEndTest.delayedCleanupFailureOffersRetryInAlreadyOpenSettingsAndKeepsBothRecordings |
| P0 | Если SAF не вернул дескриптор для открытия, прежний срез доступен для экспорта. После возврата доступа тот же файл открывается без потери данных | SpectrogramEndToEndTest.missingSafDescriptorKeepsOpenSliceUntilTheSameDocumentCanBeRead |
| P0 | Провайдер не выдал дескриптор записи. Повтор из настроек сохраняет все байты под новым именем, пустой документ остаётся нетронутым | SpectrogramEndToEndTest.retryAfterProviderReturnsNoWriterLeavesPlaceholderUntouched |
| P0 | Потоковый провайдер не позволил проверить пустоту документа. Приложение отказывается от дозаписи и сохраняет запись отдельно при повторе | SpectrogramEndToEndTest.retryAfterProviderCannotReadStreamDoesNotAppendWithoutVerification |
| P0 | Если записанный документ временно недоступен для чтения, повторная сверка подтверждает исходный файл без дубликата | SpectrogramEndToEndTest.retryAfterProviderCannotReadBackWrittenBytesVerifiesWithoutDuplicate |
| P0 | При открытии оборванного v8 с погрешностью без положительного значения дозы показана ошибка. Прежняя запись и выделение остаются, корректный соседний файл открывается | SpectrogramEndToEndTest.tornV8DoseErrorWithoutDoseCannotReplaceTheVisibleSpectrum |
| P0 | Прерванная запись маски 15 с невозможным числом насыщенных каналов не предлагает ремонт после пересоздания экрана. Отмена сохраняет исходные байты | SpectrogramRecoveryUiTest.tornLiveSaturationCannotOfferRepairAfterHomeRecreation |
| P0 | Различающиеся шкалы внутри записи требуют отдельной части с разрывом. После пересоздания экрана выбирается только новая дельта, сумма на разных шкалах отклоняется | SpectrogramRecordingRegressionTest.resumeAfterMixedCalibrationShowsSeparatePartAndOnlyNewCounts |
| P0 | Укороченная рабочая копия блокирует экспорт даже для сохранившихся строк. После повторного открытия исходной записи экспорт возвращает точные счётчики, время и калибровку | SpectrogramEndToEndTest.changedRowCountDuringRevalidationRefusesExportUntilTheOriginalIsReopened |
| P0 | После подтверждения запуска подмена предыдущей части файлом другого прибора видна как ошибка записи, сбор счётчиков продолжается | SpectrogramSessionTest.changedEarlierPartAfterStartShowsWriteErrorAndKeepsAcquiringDeviceCounts |
| P0 | Удержание на графике и быстрый перенос обеих границ без промежуточного движения дают точный спектр при экспорте | SpectrogramEndToEndTest.heldPlotSelectsRowsAndQuickHandleReleasesReachTheExportedSpectrum |
| P0 | Вставка отрицательной и дробной границ в архиве без времени отклоняется. После исправления выделяются именно запрошенные строки | SpectrogramEndToEndTest.pastedNegativeRowsAndFractionsNeverSelectAChangedRange |
| P0 | Повторная команда открытия и повторная доставка выбора во время медленного копирования SAF не создают вторую копию. После поворота используется исходный временный файл. | SpectrogramEndToEndTest.delayedSafCopyContinuesAfterRotationAndUsesExactlyOneStagingFile |
| P0 | Отмена чтения SAF после поворота сохраняет исходный срез и удаляет незавершённую копию. Повторное открытие успешно | SpectrogramEndToEndTest.cancellingDelayedSafCopyAfterRotationPreservesTheSliceAndAllowsRetry |
| P0 | Закрытие экрана во время чтения SAF удаляет только временную копию. После открытия доступны предыдущий срез и повторная загрузка | SpectrogramEndToEndTest.closingActivityDuringSafCopyDiscardsOnlyThePendingFileAndAllowsReopening |
| P0 | Абсолютный путь из прежних настроек отображается в настройках. Повторная публикация в занятую папку сохраняет обе записи и открывает новую | SpectrogramEndToEndTest.absoluteWorkingDirectorySurvivesUpgradeAndRetriesPublicationFromSettings |
| P0 | Прямая запись в документ, чтение через две папки SAF с проверкой блокировки из другого процесса, отмена чтения, продолжение и открытие той же записи из списка | SpectrogramEndToEndTest.directDocumentSurvivesLiveReadersResumeAndPickerReopen |
| P0 | Повторная публикация по локальному URI сохраняет байты занятого файла, открывается именно новая копия | SpectrogramEndToEndTest.fileUriWorkingDirectoryKeepsTheOccupiedRecordingAndReopensTheRetriedCopy |
| P0 | Прежний профиль без сохранённого интервала остаётся с выключенной записью при повторном открытии настроек | SpectrogramStartupTest.existingProfileMigrationPersistsExplicitOffAcrossSettingsRestart |
| P0 | На новом профиле выбор выключенной записи заменяет исходный интервал и сохраняется при повторном открытии настроек | SpectrogramStartupTest.settingsChooserPersistsExplicitOffFromFreshDefaultAfterRestart |
| P0 | Занятый источник и занятое имя копии при восстановлении сохраняют оба файла, повтор после снятия блокировки открывает 259 строк | SpectrogramRecoveryUiTest.occupiedRecoveryTargetRemainsIntactWhenBusySourceFailsAndRetrySucceeds |
| P0 | Фон до паузы и сигнал после неё сохраняют исходные границы после прокрутки туда и обратно, оба файла имеют точные отсчёты, калибровку и время | SpectrogramEndToEndTest.backgroundBeforePauseAndSignalAfterItSurviveTimelineRoundTrip |
| P0 | Редактор отвергает интервал внутри паузы и обратный порядок времени. После исправления границ и поворота экспорт содержит только выбранные строки | SpectrogramEndToEndTest.intervalEditorRejectsGapOnlyAndReversedTimesThenRotatesAndExportsExactSlice |
| P0 | Повреждённая последняя строка не допускает копирования и продолжения до и после поворота. Отмена сохраняет исходные байты и предложение восстановления | SpectrogramRecoveryUiTest.ambiguousAppendOnlyCopyIsRefusedAndOriginalStaysIntact |
| P0 | Подтверждение закрытия после поворота не удаляет подменившую старую запись. После повторного открытия экспорт берёт строки новой записи | SpectrogramEndToEndTest.confirmingCloseAfterRotationCannotClearAReplacementArchive |
| P0 | Сохранение из старого диалога при смене архива не создаёт файл. Экспорт нового среза содержит только его отсчёты | SpectrogramEndToEndTest.savingFromAnObsoleteDialogCannotExportThePreviousArchive |
| P0 | После пересоздания экрана запрос папки по-прежнему предшествует выбору прибора | SpectrogramStartupTest.initialFolderDecisionPrecedesDeviceSelectionEvenAfterRecreation |
| P0 | Отмена открытия прерванной записи | SpectrogramRecoveryUiTest.cancelKeepsInterruptedOriginal |
| P0 | Просмотр неподтверждённого хвоста без изменения оригинала | SpectrogramRecoveryUiTest.inspectUnconfirmedTailWithoutRepair |
| P0 | Восстановление на копии после пересоздания экрана | SpectrogramRecoveryUiTest.repairOpensCompletedCopyAfterRecreation |
| P0 | Перезапуск и единственная команда после поворота | SpectrogramSessionTest.restartConfirmationAfterRecreationSendsOnlyOneCommand |
| P0 | Подтверждение продолжения выбранной серии в сервисе | SpectrogramSessionTest.resumeChooserNeedsConfirmationAndForwardsTheChosenArchive |
| P0 | Рост рабочего файла, остановка и повторное чтение | SpectrogramEndToEndTest.liveDocumentGrowsAndReopensWithExactStoppedCounts |
| P0 | Закрытие предыдущих частей во время записи | SpectrogramEndToEndTest.closingCompletedPartsRebasesSignalDropsOldBackgroundAndKeepsWriting |
| P0 | Сохранение среза и фона, повторное чтение обоих спектров, проверка пустой основы имени и недопустимых точек | SpectrogramEndToEndTest.pickerToTwoNativeSpectraWithRotationAndInvalidName |
| P0 | Экспорт только фона и проверка имени, включая управляющий символ DEL | SpectrogramEndToEndTest.backgroundOnlyExportRejectsIllegalNamesThenSavesExactlyOnce |
| P0 | Блокировка экспорта сразу после нажатия «Сохранить», отмена при отложенной проверке и повторная попытка | SpectrogramEndToEndTest.exportWaitsForVerificationAndCancelRestoresButtonAfterRotation |
| P0 | Повреждённая середина архива, запрет экспорта и возврат к оригиналу | SpectrogramEndToEndTest.damagedInteriorRefusesExportWhileFirstPageRemainsReadable |
| P0 | Конвертация TXT из списка в ASWF, публикация и повторное открытие со сверкой заголовка, начального времени, шкалы и наличия координат | SpectrogramEndToEndTest.pickerConvertsLegacyTextToPreviewedNameAndReopensPublishedBytes |
| P0 | Открытие локальной записи без доступа к рабочей папке | SpectrogramEndToEndTest.inaccessibleWorkingTreeFallsBackToLocalRecordingWithoutChangingFolder |
| P0 | Замена и закрытие архива без удаления документов | SpectrogramEndToEndTest.replacingThenClosingResetsBothHandlesAndKeepsSourceFiles |
| P0 | Отказ при сохранении фона сохраняет сигнал и позволяет повторить экспорт пары | SpectrogramEndToEndTest.failedSecondExportKeepsSignalAndAllowsRetryOfBothFiles |
| P0 | Повторная публикация из настроек пропускает некорректную запись очереди и отделяет повреждённую копию от проверенной записи | SpectrogramEndToEndTest.retryFromSettingsSeparatesDamagedBackupFromVerifiedRecording |
| P0 | Смена калибровки внутри среза и фона, отказ от вычитания и восстановление после выбора совместимого фона | SpectrogramEndToEndTest.mixedCalibrationRejectsDifferenceAndRecoversAfterReselection |
| P0 | Повторное открытие тех же сигнала и фона не ждёт занятую очередь чтения, смена границ блокирует экспорт до готовности | SpectrogramEndToEndTest.reopenedExactSliceDoesNotQueueBehindAnotherRead |
| P0 | При задержке чтения видны прежние кривые, экспорт заблокирован до пересчёта и сохраняет последний выбранный интервал | SpectrogramEndToEndTest.delayedPreviewKeepsLastCurvesAndExportsOnlyLatestInterval |
| P0 | При повторной публикации занятый документ сохраняется побайтно, незаписанный оригинал остаётся в очереди до успешной попытки с новым именем | SpectrogramEndToEndTest.retryRefusesOccupiedDestinationAndSavesToANewFile |
| P0 | Команда из старого меню сохраняет три части. Повторное закрытие переносит фон в новую часть, убирает пересекающий границу срез и позволяет продолжать запись | SpectrogramEndToEndTest.staleCloseCannotRemoveANewerPartAndFreshCloseRebasesItsBackground |
| P0 | Переход к последней строке, сокращение буфера при нехватке памяти, возврат к началу, поступление новой строки и экспорт среза через границу вытеснения | SpectrogramEndToEndTest.memoryPressureTrimsTheLiveTailButKeepsEarlierRowsSelectableAndExportable |
| P0 | Нехватка памяти при просмотре истории, возврат к последней строке до прихода нового кадра и сохранение исходных данных среза | SpectrogramEndToEndTest.returningFromHistoryAfterMemoryPressureHonorsTheNewLimitWithoutAnotherFrame |
| P0 | При незавершённой записи выход и возврат сохраняют обе части, импорт заблокирован, отмена очистки сохраняет выделения, а после закрытия завершённых частей запись продолжается | SpectrogramEndToEndTest.busyRecorderBlocksImportAndClearCanCloseOnlyFinishedParts |
| P0 | Отсутствие предыдущей части при продолжении сохраняет исходную серию и резерв имён. Возврат файла и повторный запуск восстанавливают оба файла с точной суммой и длительностью | SpectrogramRecordingRegressionTest.resumeAfterMissingEarlierPartKeepsCatalogAndRetriesWithAllRows |
| P0 | Экспорт 24 000 строк после сброса кэша дожидается полного расчёта, сохраняет все каналы, калибровку и время накопления | SpectrogramEndToEndTest.fullRangePreviewAfterCacheEvictionExportsEveryRowAndClearsProgress |
| P0 | Поворот и отмена импорта 100 000 строк FORMAT 3 сохраняют исходный TXT и прежнее выделение для экспорта, временный файл удаляется | SpectrogramEndToEndTest.rotatingAndCancellingLegacyConversionKeepsThePreviousArchiveAndSource |
| P1 | При проверке текущей публикации повтор недоступен. После несовпадения байтов появляется кнопка и сохраняется отдельная копия без перезаписи чужого документа | SpectrogramEndToEndTest.settingsOfferRetryOnlyAfterInFlightVerificationFails |
| P1 | Пересоздание настроек при медленном сохранении не запускает параллельный повтор. Новая запись публикуется по отдельной команде после завершения первой | SpectrogramEndToEndTest.recreatingSettingsDuringSlowRetryDoesNotStartAnotherBatch |
| P1 | Пока загружается обзор, один палец поднимают и заменяют другим. Неподвижные касания сохраняют весь диапазон, следующий щипок работает | SpectrogramEndToEndTest.replacingALiftedFingerDuringOverviewCannotInventAnotherTimeZoom |
| P1 | Смещение только при отпускании отменяет ожидающий обзор. Прокрутка сохраняет группировку, автоконтраст обновляется для новых строк | SpectrogramEndToEndTest.dragFirstDetectedOnReleaseInterruptsPendingPinchOverview |
| P1 | Первый палец касается оси энергии и переходит на поле до второго касания. После загрузки обзора меняется только диапазон каналов | SpectrogramEndToEndTest.energyAxisChosenAtDownSurvivesMovingOntoPendingOverview |
| P1 | Второй щипок во время загрузки обзора начинается по горизонтали. Позднее вертикальное движение большей амплитуды не меняет выбранную ось | SpectrogramEndToEndTest.horizontalPinchOnPendingOverviewStaysHorizontalAfterLargerVerticalMotion |
| P1 | Третье касание прерывает второй щипок во время загрузки обзора. После отпускания всех пальцев масштабирование каналов снова доступно | SpectrogramEndToEndTest.thirdContactCancelsTheSecondPinchWhileTheOverviewLoads |
| P1 | Диагональная прокрутка отменяет обзор только при пересечении порога движения. Сохраняются высота групп и направление прокрутки на странице из кэша | SpectrogramEndToEndTest.diagonalDragCancelsOverviewAtTouchSlopAndKeepsTheTimeBin |
| P1 | Щипок с оси времени заменяет ещё не показанный обзор. Даже при большем горизонтальном смещении ширина диапазона каналов сохраняется | SpectrogramEndToEndTest.timeAxisPinchCanReplacePendingOverviewDespiteLargerHorizontalMotion |
| P1 | Импорт v7 с произвольными полями 11–20 сохраняет дозу и не создаёт измерений v8. После поворота выделение экспортируется с исходными отсчётами, временем и калибровкой | SpectrogramEndToEndTest.v7OpaqueExtensionsDoNotBecomeV8MeasurementsDuringSelectionAndExport |
| P1 | После переименования выбранного документа его новое имя появляется в сведениях и на панели выбора. Поворот сохраняет отметку, открывается исходный спектр | SpectrogramEndToEndTest.providerRenameUpdatesOpenDetailsAndPreservesCheckedDocumentAcrossRotation |
| P1 | Провайдер переименовывает запись между нажатием и отпусканием пальца. Выбор показывает новое имя и открывает исходный документ | SpectrogramEndToEndTest.providerRenamesDocumentUnderFingerBeforeSelectionIsCommitted |
| P1 | После изменения даты во время чтения повторный запрос обновляет дату и порядок записей. Выбор сохраняется после поворота и открывается нужный файл | SpectrogramEndToEndTest.metadataRetryUpdatesTheVisibleDateAndSortBeforeOpeningTheSelectedRecording |
| P1 | Прерывание инерционной прокрутки к концу файла у края страницы сохраняет строку под пальцем. Обратный сдвиг на 36 строк и переход в конец работают | SpectrogramEndToEndTest.catchingForwardFlingKeepsVisibleRowsAndAllowsImmediateReversal |
| P1 | При движении к началу файла новое касание останавливает инерцию у края страницы. После обратного сдвига доступно начало файла | SpectrogramEndToEndTest.catchingBackwardFlingKeepsVisibleRowsAndAllowsImmediateReversal |
| P1 | Сравнение всплеска на границе года сохраняет обе даты, интервал фона и выбранную строку при повороте. Обе подписи помещаются на панели шириной 320 dp | SpectrogramEndToEndTest.burstAcrossMidnightKeepsBothDatesAndReferenceThroughRotation |
| P1 | Для всплеска в первой строке поиск показывает действительное время последующего фона и после поворота открывает исходное событие | SpectrogramEndToEndTest.burstAtFirstRowUsesLaterReferenceWithItsRealTimes |
| P1 | При возможном дрейфе один импульс за час отличим от нуля на графике и в описании для доступности. Поворот и сравнение сохраняют выбранную точку | SpectrogramEndToEndTest.driftGraphPreservesOneCountPerHourThroughRotationAndComparison |
| P1 | Замена пальца без движения не меняет диапазон каналов сравнения. Следующий жест меняет масштаб | SpectrogramEndToEndTest.stationaryFingerReplacementKeepsComparisonChannelsAndNextPinchWorks |
| P1 | Замена пальца без движения сохраняет шкалу скорости счёта. Следующий жест меняет масштаб | SpectrogramEndToEndTest.stationaryFingerReplacementKeepsComparisonRateScaleAndNextPinchWorks |
| P1 | При отпускании первого пальца график учитывает последнее расстояние по горизонтали | SpectrogramEndToEndTest.comparisonPinchUsesFinalHorizontalDistanceWhenFirstFingerLifts |
| P1 | При отпускании второго пальца график учитывает последнее расстояние по вертикали | SpectrogramEndToEndTest.comparisonPinchUsesFinalVerticalDistanceWhenSecondFingerLifts |
| P1 | После увеличения, сдвига и поворота экрана показания обоих крайних каналов сравнения сохраняются | SpectrogramEndToEndTest.comparisonKeepsBothProbedEdgeChannelsAfterZoomPanAndRotation |
| P1 | В двухканальном сравнении на максимальном увеличении можно сдвинуться на канал до и после поворота экрана | SpectrogramEndToEndTest.twoChannelComparisonPansOneChannelAtMaximumZoomBeforeAndAfterRotation |
| P1 | При увеличении двухканального сравнения в окне остаётся видимый канал, даже если последний скрыт как переполнение | SpectrogramEndToEndTest.twoChannelComparisonNeverZoomsIntoOnlyTheHiddenOverflowChannel |
| P1 | Заголовки всех четырёх режимов сравнения различают малые скорости счёта и согласованы с показаниями каналов | SpectrogramEndToEndTest.rareRatesInComparisonHeadersMatchProbesInAllFourModes |
| P1 | 24 импульса за 48 000 секунд не превращаются в ноль на встроенном и развёрнутом графиках | SpectrogramEndToEndTest.rareCountsRemainVisibleInBothPreviewAndExpandedProbe |
| P1 | Без частных записей отмена, некорректный ответ и отсутствие системного выбора папки не мешают экспорту текущего выделения | SpectrogramEndToEndTest.cancelledFirstFolderRequestWithoutPrivateFilesLeavesTheCurrentSelectionUsable |
| P1 | Очистка поиска показывает отмеченный документ, возврат из списка сбрасывает отметки и игнорирует запоздалый результат выбора папки | SpectrogramEndToEndTest.pickerClearAndBackDiscardChecksAndIgnoreALateTreeResult |
| P1 | При повороте открытые сведения о TXT сохраняют источник и обновляют имя копии при новом конфликте | SpectrogramEndToEndTest.pickerDetailsStayOpenAcrossRotationAndTrackNewTxtNameConflicts |
| P1 | При потере папки во время пересоздания прежнее окно не перекрывает новую папку, выбранные документы сохраняются | SpectrogramEndToEndTest.lostFolderDuringPickerRestoreCannotResurrectAnOldDialogOverTheNewTree |
| P1 | Старый интервал между шагами списка не округляется при пересоздании и отмене, явный выбор сохраняется | SpectrogramEndToEndTest.legacyRecordingIntervalStaysUnselectedUntilAnExplicitQuickChoice |
| P1 | Касание оси энергии с небольшим дрожанием сохраняет точные заданные границы до начала прокрутки | SpectrogramEndToEndTest.energyAxisTapWithJitterKeepsTheExactRequestUntilARealDrag |
| P1 | Касание и отмена на оси времени без выхода за порог жеста сохраняют положение окна | SpectrogramEndToEndTest.timeAxisTapAndCancellationStayStillBelowTouchSlop |
| P1 | Прокрутка по оси энергии учитывает точку отпускания даже без промежуточного события движения | SpectrogramEndToEndTest.energyDragUsesTheReleasePositionEvenWhenAndroidCoalescesMoves |
| P1 | Прокрутка внутри графика без промежуточных событий не открывает пробу и не начинает двойное касание | SpectrogramEndToEndTest.releaseInsideThePlotCanPanWithoutOpeningAProbeOrStartingADoubleTap |
| P1 | Второй палец на разделителе возвращает ширину графиков и отменяет сохранение размера | SpectrogramEndToEndTest.secondTouchOnChartDividerCancelsAnUncommittedResize |
| P1 | Диагональное движение при отпускании за системным порогом прокручивает график по преобладающей оси | SpectrogramEndToEndTest.diagonalReleaseBeyondTouchSlopScrollsAlongTheDominantAxis |
| P1 | Отмена движения ползунка шкалы возвращает оба поля черновика и предпросмотр | SpectrogramEndToEndTest.cancellingAColorDragRestoresBothDraftFieldsAndTheLivePreview |
| P1 | Смена пальцев на неподвижном ползунке сохраняет автоматический диапазон | SpectrogramEndToEndTest.replacingAStationaryColorHandleFingerCannotTurnOffAutomaticRange |
| P1 | Ползунок шкалы учитывает точку отпускания без промежуточных событий | SpectrogramEndToEndTest.colorLimitUsesTheReleasePointWithoutIntermediateMoves |
| P1 | Поворот во время изменения шкалы возвращает черновик до начала движения ползунка | SpectrogramEndToEndTest.rotationDuringColorDragKeepsTheDraftThatPrecededTheTouch |
| P1 | Диалог энергии округляет значения до сотых, подтверждение и правка одного поля сохраняют точность нетронутых границ | SpectrogramEndToEndTest.roundedEnergyFieldsKeepUntouchedBoundsExact |
| P1 | Вставка энергии с десятичной запятой сохраняет исходные границы и видимые каналы при повороте | SpectrogramEndToEndTest.decimalCommaInEnergyRangeKeepsTheRequestedChannelsAfterRotation |
| P1 | Дробные пределы осей среднего и пикового счёта принимают запятую, переживают пересоздание и не влияют друг на друга | SpectrogramEndToEndTest.decimalCommaInRateAxisPersistsExactLimitsWithoutChangingTheOtherTrace |
| P1 | Полоса от −0,5 до 3,25 кэВ после вставки и пересоздания включает только каналы 0, 1 и 2 | SpectrogramEndToEndTest.decimalCommaInBandIncludesOnlyOriginalChannelsBetweenTheEnteredEnergies |
| P1 | Неверная группировка, включая отрицательные, дробные и слишком большие значения, сохраняет масштаб и выбранный срез | SpectrogramEndToEndTest.invalidPastedGroupingCannotReplaceTheCommittedStrideOrItsSlice |
| P1 | Знак минус и разделитель дроби при вставке интервала поиска не исчезают. В настройки попадает только исправленный интервал | SpectrogramEndToEndTest.pastedInvalidBurstGapCannotBecomeAPositiveIntervalOrChangeSearchPreferences |
| P1 | Повторное подтверждение полосы после поворота не округляет границы до соседних каналов и сохраняет измеренную скорость счёта | SpectrogramEndToEndTest.reopeningAnEnergyBandWithoutEditsCannotIncludeTheAdjacentChannel |
| P1 | Смешанные разделители, единицы, переполнение и потеря точности до нуля отклоняются в соответствующем поле энергии или скорости счёта | SpectrogramEndToEndTest.malformedDecimalPasteNeverAppliesAPartialEnergyOrAxisValue |
| P1 | Дробные номера каналов отклоняются до округления до целого или нуля. После исправления интегрируются только указанные каналы | SpectrogramEndToEndTest.pastedFractionalChannelsCannotRoundToIntegersBeforeValidation |
| P1 | Диагональный щипок на временной или энергетической оси изменяет только выбранную шкалу, обе сохраняются при пересоздании | SpectrogramEndToEndTest.diagonalPinchStartingOnAnAxisChangesOnlyThatAxisAcrossRecreation |
| P1 | Короткий щипок возвращает прежнюю группировку каналов, энергетическое окно и срез. Следующий щипок меняет масштаб | SpectrogramEndToEndTest.smallHorizontalPinchSnapsBackWithoutLosingRequestedEnergyOrSelection |
| P1 | Второе касание шкалы обзора отменяет перенос независимо от порядка отпускания пальцев. Следующий жест доходит до обоих концов записи | SpectrogramEndToEndTest.secondTouchOnTimelineCancelsDragAndDoesNotSeekWhenTheFirstFingerLifts |
| P1 | При двух конфликтах имён TXT уведомление SAF обновляет предлагаемое имя и открытые подробности. Копия публикуется под третьим именем, занятые файлы целы | SpectrogramEndToEndTest.pickerRecalculatesTxtDestinationWhenAnotherFileClaimsThePreviewedName |
| P1 | Вставка строки выше пальца откладывается до отпускания. Нажатие открывает исходную запись | SpectrogramEndToEndTest.pickerDefersReorderingUntilTouchUpAndOpensTheOriginalRow |
| P1 | При смене границ среза, чувствительности или режима нужен новый поиск. Смена одной группировки работает и без доступа к архиву | SpectrogramEndToEndTest.regroupRequiresTheSameSliceSensitivityAndSearchModes |
| P1 | Повторный поиск только роста сохраняет исходный срез и настройки всплесков | SpectrogramEndToEndTest.growthOnlySearchLeavesBurstPreferencesAndRerunsItsOriginalSlice |
| P1 | При замене неподвижного пальца третьим касанием масштаб времени и каналов сохраняется. Следующий щипок работает по обеим осям | SpectrogramEndToEndTest.stationaryFingerReplacementCannotZoomTimeOrChannelsAndNextPinchStillWorks |
| P1 | Каждое неверное поле пределов цвета отмечается отдельно. При округлении разных значений до одного float шкала не сохраняется | SpectrogramEndToEndTest.colorLimitsMarkOnlyInvalidFieldsAndRejectValuesThatCollapseAtFloatPrecision |
| P1 | Перетаскивание на нулевой записи сохраняет обе нулевые границы и режим шкалы. Исходная шкала принимается, обратный диапазон отклоняется. | SpectrogramEndToEndTest.flatZeroRecordingAcceptsOriginalScaleAndRejectsAnInvertedDraft |
| P1 | Для знаковой шкалы проверяется порядок пределов. Возврат к сигналу восстанавливает его собственную ручную шкалу | SpectrogramEndToEndTest.signedColorScaleKeepsOnlyUpperErrorAndRestoresManualSignalRange |
| P1 | При замене фона карта и шкала не мигают. До получения новой разности автоподбор сохраняет пределы, зонд скрыт. При смене сетки шкала соответствует данным. После скрытия фона запоздавший расчёт не возвращает разность, экспорт содержит выбранный сигнал | SpectrogramEndToEndTest.pendingDifferenceFollowsReplacedBackgroundAndNeverRevivesAfterHide |
| P1 | URI файла с именем хоста не раскрывает одноимённую локальную папку. Выборщик открывает запись устройства и сохраняет настройку | SpectrogramEndToEndTest.fileUriWithHostCannotRedirectPickerToALocalPath |
| P1 | После перехода к другой калибровке редактор показывает действительные границы. Диапазон 2000–2200 кэВ принимается только на второй шкале | SpectrogramEndToEndTest.timeWindowAcrossCalibrationChangeDropsOldEnergyRequest |
| P1 | Редактор отмечает каждый канал вне диапазона в соответствующем поле, после исправления пересчитывает график и возвращает полный диапазон | SpectrogramEndToEndTest.bandEditorMarksEachInvalidChannelAndAppliesOnlyCorrectedLimits |
| P1 | Поиск серии продолжения учитывает число частей и фильтр, отмена подтверждения сохраняет порядок и байты файлов | SpectrogramRecoveryUiTest.resumeSearchSelectsTheFilteredSeriesAndCancellationPreservesBothRecordings |
| P1 | После выбора логарифмической шкалы через меню пиксели ниже и выше заданного диапазона совпадают с крайними цветами палитры до и после поворота | SpectrogramEndToEndTest.logScaleSaturationColorsFromMenuMatchExactPixelsBeforeAndAfterRotation |
| P1 | При пустом списке записей после отмены выбора папки повторный выбор SAF позволяет выделить файл | SpectrogramMetadataCacheTest.emptyDeviceListOpensFolderChooserAndRetriesIntoPickedSafTree |
| P1 | Повторный поиск из прежнего окна при замене архива закрывает старый диалог и оставляет новый архив без результатов | SpectrogramEventsTest.rejectedStaleRetryAfterArchiveReplacementStartsNoSearch |
| P1 | Меню шкалы, поворот и сверка цвета сгруппированной строки для линейной, корневой и логарифмической шкал | SpectrogramEndToEndTest.sqrtScaleFromRealMenuSurvivesRotationAndChangesRenderedRow |
| P1 | После пересоздания полного сравнения сохраняются режим разности, ручной масштаб и оба диапазона | SpectrogramScreenTest.fullComparisonRestoresZoomModeAndSelectionAcrossRecreate |
| P1 | Изменение скрытого фона и возврат к сравнению перед сохранением двух спектров с разными длительностями | SpectrogramEndToEndTest.hiddenBackgroundRangeEditRestoresPairPreviewAndExactSums |
| P1 | Исчезнувшая локальная подпапка и повторное открытие списка с чистым выбором | SpectrogramMetadataCacheTest.pickerRecoversFromVanishedSubfolderAndReopensWithCleanSelection |
| P1 | Удаление текущей подпапки SAF и повторный выбор корня с сохранением выделения | SpectrogramMetadataCacheTest.pickerRecoversFromDeletedSafSubfolderAndRestoresSelectionOnReselection |
| P1 | Некорректный ответ системного выбора папки не сбрасывает выбор файлов | SpectrogramMetadataCacheTest.pickerRejectsMalformedFolderResultAndKeepsWorkingSelection |
| P1 | Поиск всплесков у обоих краёв архива сохраняет границы при переходах и повороте, показывает номер и доступность соседних событий | SpectrogramEventsTest.positiveSearchNavigatesBetweenDataEdgesAndSurvivesRotation |
| P1 | Старый диалог палитры после замены архива другой записью сохраняет фактическую шкалу и настройки | SpectrogramEndToEndTest.paletteDraftCannotCommitAgainstNonEmptyReplacementAndKeepsVisibleScale |
| P1 | Ошибка границы и возврат к автоматической шкале в редакторе средней скорости счёта | SpectrogramScreenTest.meanAxisDialogAttributesInvalidBoundsAndAppliesRange |
| P1 | Ошибка границы и возврат к автоматической шкале в редакторе пиковой скорости счёта | SpectrogramScreenTest.peakAxisDialogAttributesInvalidBoundsAndAppliesRange |
| P1 | Укрупнение поверх разных калибровок сохраняет временные координаты без ложных сумм, возврат к шагу 1 восстанавливает все отсчёты | SpectrogramNavigationTest.mixedGroupingPreservesTimelineAndZoomRestoresOriginalCounts |
| P1 | Перемещение по времени внутри открытой страницы привязывает видимую строку к верху и не перезагружает страницу | SpectrogramNavigationTest.timelineSeekAnchorsVisibleRowAtTopWithoutReloadingPage |
| P1 | Диалог исторического окна при обратном времени объясняет переход к номерам строк и сохраняет оба выделения | SpectrogramEventsTest.unsupportedHistoricalWindowExplainsRowFallbackAndKeepsSelections |
| P1 | После выбора папки через системный диалог все четыре порядка сортировки и поиск сохраняют отмеченный документ и доступность открытия | SpectrogramMetadataCacheTest.pickerSortFilterAndSelectionAfterFolderChoiceReturn |
| P1 | Обновление при активном фильтре и смене заголовка с прежней датой сохраняет выбор файла под новым названием | SpectrogramMetadataCacheTest.pickerSelectionSurvivesFilterRefreshWhileOpen |
| P1 | Неверные границы шкалы не применяются. Отмена возвращает палитру, функцию шкалы и сохранённые пределы | SpectrogramEndToEndTest.invalidColorLimitsDoNotApplyAndCancelRestoresVisibleChoices |
| P1 | Ввод дробных границ с запятой и поворот при открытом выборе палитры сохраняют черновик. Подтверждённые параметры переживают повторный поворот | SpectrogramEndToEndTest.decimalLimitsAndOpenPaletteDraftSurviveRecreationThenCommit |
| P1 | Отмена поиска до обработки результата, повторный запуск и возврат к параметрам после пересоздания экрана | SpectrogramEventsTest.searchCancelRetryAndNarrowResultsSurviveRecreation |
| P1 | Пустой просмотр блокирует команды для записи, позволяет переключить фон и вид пауз и закрывается без подтверждения | SpectrogramSessionTest.emptyArchiveMenuTogglesDisplayAndClosesViewDirectly |
| P1 | Отмена перетаскивания шкалы сохраняет окно, переход к концу и обратное движение достигают исходных строк | SpectrogramNavigationTest.timelineDragClampsAtEndAndCancelKeepsViewport |
| P1 | Неверные и обратные границы сохраняют диалог, допустимый диапазон выбирает точные исходные строки | SpectrogramNavigationTest.rowIntervalDialogRejectsInvalidInputAndAppliesInclusiveRows |
| P1 | Нехватка памяти в фоне сохраняет архив и срез на границе блоков. После возврата экспортируются точные исходные строки | SpectrogramEndToEndTest.stoppedViewerReleasesCacheAndRestoresExactSelectionUnderMemoryPressure |
| P1 | Завершение горизонтального жеста после смены записи сохраняет масштаб новой записи и позволяет экспортировать её срез | SpectrogramEndToEndTest.releasingAPinchAfterSourceChangeDoesNotRescaleTheReplacement |
| P1 | При смене архива старый диалог поиска не сохраняет черновик группировки. Новый срез экспортируется без старых результатов | SpectrogramEndToEndTest.obsoleteSearchCannotApplyItsGroupingOrResultsToAReplacementArchive |
| P1 | Подтверждение пробы после замены архива не выделяет строку с тем же номером в другой записи. Выбранный заново диапазон экспортируется точно | SpectrogramEndToEndTest.obsoleteProbeCannotSelectTheSameRowInAnotherArchive |
| P1 | Завершение группы во время масштабирования удерживает выбранную строку под пальцами, возврат к концу показывает новую строку и минуту | SpectrogramEndToEndTest.liveAppendDuringPinchKeepsThePivotAndCanReturnToTheNewTail |
| P1 | Два жеста над полосой паузы между файлами раскрывают исходные строки. Экспорт берёт ровно пять строк с каждой стороны с точным временем и калибровкой | SpectrogramEndToEndTest.twoPinchesCenteredOnThePauseKeepBothPartsAndExportOnlyTheSelectedRows |
| P1 | Выбор другой папки, отказ в доступе и возврат к отмеченному файлу | SpectrogramEndToEndTest.treeCancelInvalidGrantAndReselectionRetainCheckedFile |
| P1 | Вложенные папки и исходный порядок после обновления и поворота | SpectrogramEndToEndTest.nestedPickerKeepsBothFilesAndManualOrderAfterRefreshAndRotation |
| P1 | Изменение списка поставщиком документов во время касания | SpectrogramEndToEndTest.providerNotificationDuringTouchRefreshesWithoutLosingCheckedFile |
| P1 | Сортировка, предпросмотр и ручной порядок нескольких записей | SpectrogramEndToEndTest.sortAndPreviewPreserveManualOrderAcrossCancelAndRotation |
| P1 | Интервал записи и видимость фона в быстром меню | SpectrogramEndToEndTest.quickRecordingIntervalAndBackgroundToggleSurviveRecreation |
| P1 | Настройки записи и очистка кэша. Возврат системной кнопкой и стрелкой в шапке сохраняет открытый архив и число строк | SpectrogramEndToEndTest.recordingSettingsRoundTripThroughTheMenuAndKeepTheArchive |
| P1 | Выбор времени на границе года с проверкой при смене даты и поворотом обоих диалогов | SpectrogramEndToEndTest.midnightSelectionRetainsDateAndTimePickersAcrossRotation |
| P1 | Ручная группировка времени, масштаб, сброс и точный экспорт | SpectrogramEndToEndTest.timeMenuZoomDetailAndResetPreserveExactExportAcrossRotation |
| P1 | Ручная группировка каналов, подгонка и информация о файле | SpectrogramEndToEndTest.manualChannelGroupingThenFitKeepsTheOpenedRecording |
| P1 | Ограничение энергии и сброс после пересоздания экрана | SpectrogramEndToEndTest.invalidEnergyThenPreciseBoundsAndResetAcrossRecreation |
| P1 | Выделение в обратном направлении и сравнение с фоном | SpectrogramEndToEndTest.drawnSliceComparesToFixedBackgroundAndSurvivesRotation |
| P1 | Восстановление скрытого фона и копирование сигнала | SpectrogramEventsTest.backgroundMenuRestoresHiddenRegionCopiesSignalAndLimitsDefaultToFirstPart |
| P1 | Курсор по группам, подробности строки и точное выделение | SpectrogramEndToEndTest.groupedProbeMovesOneGroupAndSelectsExactRowsAfterRotation |
| P1 | Трек выделенного интервала и детали строки в WebView карты | SpectrogramEndToEndTest.selectedTrackAndRowDetailReachTheMapWebView |
| P1 | Выбор кривых и пересчёт полосы по исходным каналам | SpectrogramEndToEndTest.chartsEnforceTwoTracesAndRecomputeBandInOriginalChannels |
| P1 | Поиск по команде и сохранение области при повороте | SpectrogramEventsTest.searchOnlyOnCommandAndKeepSelectedScopeAcrossRotation |
| P1 | Серия всплесков, переходы по тренду и сравнение | SpectrogramEventsTest.burstSeriesNavigationAndTrendSurviveRecreation |
| P1 | Переключение проекции, поворот и переход к исходному пику | SpectrogramEventsTest.openPeakAfterModeSwitchAndRotation |
| P1 | Сравнение доступно после выбора диапазона и сохраняет масштаб | SpectrogramEventsTest.comparisonFillsScreenAndRetainsZoom |
| P1 | Автоподбор контраста ждёт окончания касания после прокрутки, после отмены учитывает неполную последнюю группу и пересчитывает шкалу при возврате | SpectrogramEndToEndTest.delayedAutoRangeWaitsForReleaseAndRefitsOnlyTheCurrentPage |
| P1 | Переход к неполной последней группе и три быстрых жеста до загрузки страницы. При ×1 высота строк увеличивается, цветовая шкала сохраняется | SpectrogramNavigationTest.openFittedZoomAndReachPartialLastGroup |
| P1 | Точная страница ×1 приходит во время растяжения. Под пальцами остаётся та же строка, после отпускания сохраняется её удвоенная высота | SpectrogramEndToEndTest.rawPageArrivingDuringSpreadKeepsThePivotAndRowHeight |
| P1 | Два разведения пальцев во второй части записи сохраняют строку под пальцами и полосу паузы после загрузки ×1 | SpectrogramEndToEndTest.pendingRawSpreadInSecondPartSkipsPauseBand |
| P1 | Первый жест во время автоматической подгонки | SpectrogramNavigationTest.initialOverviewUsesTheLaidOutPlotAndHonorsEarlyTouch |
| P1 | Инерционная прокрутка через границу страницы и возврат к началу | SpectrogramNavigationTest.flickCoastsAcrossRawPageAndReverseStopsAtFirstRow |
| P1 | Слежение за растущей записью только в конце | SpectrogramNavigationTest.liveScrollFollowsOnlyWhileLastRowIsVisible |
| P0 | В активной записи при группировке ×10 сохранить видимое время и шаг при добавлении строки, переходе к концу и начале следующей группы | SpectrogramNavigationTest.wideLivePageKeepsItsGridThroughFollowAndPartialGroup |
| P1 | Отмена поиска до получения результатов, повторный запуск и перегруппировка с сохранением среза | SpectrogramEndToEndTest.searchCancellationRetryAndEditingKeepCommittedOptionsAndSelection |
| P1 | Редактирование интервала из полноэкранного сравнения и экспорт обеих кривых после поворота | SpectrogramEndToEndTest.fullScreenComparisonReopensPeriodEditorAndExportsUpdatedRange |
| P1 | Независимый сдвиг четырёх границ, отмена перетаскивания и экспорт выделения | SpectrogramEndToEndTest.fourFileGripsMoveIndependentlyAndCancelledDragDoesNotAffectExport |
| P1 | Касание оси энергии, ошибки обоих полей и сброс заданных границ при прокрутке | SpectrogramEndToEndTest.energyAxisTapValidatesEachFieldAndHorizontalPanDropsThePreviousRequest |
| P1 | Названия Ocean и «Океан», сохранение палитры и шкалы, единственная отметка в меню | SpectrogramEndToEndTest.paletteAndScaleCommandsCheckAndPersistExactlyOneChoice |
| P1 | Переключение фона, пауз и группировки каналов при неизменном архиве | SpectrogramEndToEndTest.menuSwitchesBackgroundGapsAndGroupingWithoutChangingTheFile |
| P1 | Масштаб обеих осей полноэкранного сравнения, сдвиг, поворот, сброс и показания сигнала, фона и разности | SpectrogramEndToEndTest.comparisonGesturesKeepBothScalesAcrossRotationAndReadEachCurve |
| P1 | Пустое поле группировки, поворот с введённым значением, выбор через предпросмотр и повторное открытие архива | SpectrogramEndToEndTest.optionsBinEditorRetainsInputAndClosingArchivePreservesFile |
| P1 | Согласование сглаживания и вида кривой между полным и встроенным графиками после поворота | SpectrogramEndToEndTest.expandedStyleUpdatesInlinePreviewAndPersistsAcrossRotation |
| P1 | Архив без времени, ошибки границ и порядка строк, поворот и экспорт только последней строки | SpectrogramEndToEndTest.untimedArchiveValidatesRowBoundsAndExportsOneInclusiveRow |
| P1 | Метка паузы на оси времени, длительность по касанию и экспорт среза через паузу после поворота | SpectrogramEndToEndTest.pauseOnTimeAxisPreservesLiveTimeAndExportTimestamp |
| P1 | Суммарная длительность двух соседних пауз в одной группе строк | SpectrogramEndToEndTest.groupedTimeAxisSumsAdjacentPauses |
| P1 | Отмена рисования скрытого фона сохраняет старые границы, новое рисование показывает фон и сохраняет сигнал | SpectrogramEndToEndTest.cancelledBackgroundDrawingPreservesHiddenSelectionUntilRedraw |
| P1 | Второй палец отменяет рисование, прерванное масштабирование по обеим осям сохраняет запрос энергии и срез | SpectrogramEndToEndTest.interruptedPinchRestoresBothAxesAndDoesNotCommitDraftSlice |
| P1 | Крайние отрицательные настройки группировки, неизвестные палитра и шкала, отметка в меню и повторное сохранение в обеих ориентациях | SpectrogramEndToEndTest.corruptChannelPreferencesRecoverInBothOrientations |
| P1 | После ошибки чтения поиск показывает причину при повороте, повтор проходит без ошибки и сохраняет границы среза | SpectrogramEndToEndTest.searchReadErrorSurvivesRotationAndRetryKeepsSlice |
| P1 | Команда показа среза сохраняет короткое выделение, а показ фона целиком помещает запись на экран. Обе границы сохраняются при повороте | SpectrogramEndToEndTest.revealCentersShortSelectionAndFitsFullBackgroundWithoutChangingEither |
| P1 | Последний выбор группировки 2 → 3 → 2 отменяет ожидающий кадр для трёх каналов и сохраняет настройку после пересоздания | SpectrogramEndToEndTest.reselectingCurrentChannelGroupSupersedesPendingChange |
| P1 | При потере файла во время подгонки остаются текущая страница и выделение. После восстановления файла работают повторная подгонка и экспорт | SpectrogramEndToEndTest.failedOverviewKeepsTheLastPageAndRetryRestoresRawRows |
| P1 | Смена масштаба при загрузке страницы и перехват ожидающей подгонки прокруткой одним пальцем | SpectrogramZoomTest.offCenterPinchKeepsSourceRowWhileWaitingForWiderPage |
| P1 | Выбор времени через часы снимает ошибку исправленного поля до ОК, сохраняет ошибку другой границы и оставляет интервал без изменений до подтверждения | SpectrogramEndToEndTest.timePickerRevalidatesOnlyTheEditedBoundaryBeforeApply |
| P1 | Закрытие превью сохраняет выбранное в диалоге окно вне среза для чётного и нечётного числа строк, границы среза остаются прежними | SpectrogramEndToEndTest.closingPreviewKeepsNewViewIntervalOutsideSlice |
| P1 | Границы видимого интервала, повтор после недоступности файла и прокрутка ровно на семь строк в обе стороны без сдвига среза | SpectrogramEndToEndTest.visibleIntervalRetriesReadFailureAndDragsByExactRows |
| P1 | Переход из неполной последней группы к исходным строкам с проверкой границ группы и сохранением среза | SpectrogramEndToEndTest.partialGroupDetailOpensTheFirstRawRowWithoutLosingSelection |
| P1 | После уменьшения высоты окна и отмены прокрутки новый файл появляется выше видимой области без сдвига списка. Ранее отмеченная запись открывается с исходными данными | SpectrogramEndToEndTest.shortPickerPreservesScrolledRowAndCheckedFileWhenANewNameSortsAboveIt |
| P1 | Переход к видимому пику после временной потери файла, проверка времени, суммы, максимального канала в уведомлении и экспорта одной строки | SpectrogramEndToEndTest.visiblePeakCanBeRetriedAfterReadFailureAndReportsTheOriginalRow |
| P1 | Прокрутка на 360 строк до завершения чтения страницы, возврат к началу, повторный жест после отмены и точные границы при окне на весь буфер в 512 строк | SpectrogramEndToEndTest.delayedPageReadKeepsTheWholeDragAndReverseReachesTheFirstRow |
| P1 | Показ высоты и скорости с переводом 2 м/с в 7,2 км/ч в курсоре боковых графиков до и после группировки и поворота экрана | SpectrogramEndToEndTest.altitudeAndSpeedChartsKeepUnitsAndValuesThroughGroupingAndRotation |
| P1 | После сокращения с 30 до 29 исходных строк число групп по четыре не меняется. График сообщает об изменении записи и после повтора правильно усредняет последнюю неполную группу | SpectrogramEndToEndTest.groupedBandRejectsMissingLastRawRowAndRebuildsThePartialGroup |
| P1 | Без калибровки доступны исходные каналы. Укороченный файл вызывает ошибку графика без показа старых значений, после восстановления тот же диапазон пересчитывается | SpectrogramEndToEndTest.uncalibratedBandRejectsShortenedSourceThenRecomputesTheSameChannels |
| P1 | Живая шкала времени обновляет конец минуты и сохраняет подтверждённые блоки. Отмена жеста, последняя координата пальца и точное позиционирование при чётной, нечётной и неполной высоте | SpectrogramEndToEndTest.liveTimelineAdvancesAcrossMinuteAndCancelledSeekDoesNotMoveThePlot |
| P1 | Прокрутка шкалы времени до последней неполной группы при объединении по две строки, проверка кнопки перехода и возврат в начало | SpectrogramEndToEndTest.timelineReachesTheLastPartialGroupAndReturnsToTheStart |
| P1 | Переход по шкале времени через минутную паузу между двумя файлами с точными границами до и после выхода паузы из окна | SpectrogramEndToEndTest.timelineCrossesAPauseWithoutShiftingTheRequestedFirstRow |
| P1 | Потеря файла перед раскрытием сравнения блокирует сохранение. После возврата файла доступны исходный диапазон каналов и точная разность | SpectrogramEndToEndTest.expandedComparisonRejectsLostInputAndRetriesWithTheVisibleChannelRange |
| P1 | Выделение через полночь показывает обе даты без обрезки при ширине панели 320 dp. Несовместимые сетки исключают вычитание, сигнал остаётся доступным после поворота | SpectrogramEndToEndTest.overnightComparisonShowsBothDatesAndRefusesSubtractionAcrossCalibrations |
| P1 | Устаревший диалог палитры после закрытия записи отменяет черновик и сохраняет старые настройки при следующем открытии | SpectrogramEndToEndTest.displayDraftCannotCommitAfterTheRecordingHasBeenReplaced |
| P1 | Снятие выделения сигнала возвращает карте весь диапазон. Снятие фона скрывает предпросмотр, после поворота WebView получает полный маршрут и точную сумму первой строки | SpectrogramEndToEndTest.clearingBothIntervalsReturnsTheEntireArchiveToTheMap |
| P1 | Три последовательных увеличения с фоновой загрузкой сохраняют участок под пальцами, возврат к обзору показывает последнюю неполную группу | SpectrogramEndToEndTest.successivePinchesKeepTheFocusedRowThroughPrefetchAndReturnToTheFullArchive |
| P1 | Отмена второго жеста при задержке чтения сохраняет первый масштаб и точный срез через паузу, следующий жест и экспорт доступны | SpectrogramEndToEndTest.cancelledSecondPinchAcrossPauseKeepsFirstZoomAndExactSliceWhenReaderCatchesUp |
| P1 | Недопустимый адрес рабочей папки и отсутствие системного выбора папки не мешают открыть отмеченную локальную запись после поворота | SpectrogramEndToEndTest.brokenFolderAndMissingSystemPickerPreserveTheCheckedLocalRecording |
| P1 | Единственный канал остаётся доступен при скрытии переполнения. Встроенный и развёрнутый просмотр показывают одинаковое среднее при нажатии | SpectrogramEndToEndTest.singleChannelPreviewAndExpandedProbeAgreeWhenOverflowIsHidden |
| P1 | Поиск различает недостаточную длину среза и отсутствие событий во всей записи, поворот сохраняет результат и исходный срез | SpectrogramEndToEndTest.searchDistinguishesInsufficientSliceFromNoEventsInTheWholeRecording |
| P2 | После удаления кэша через настройки запоздалая запись заголовка не создаёт базу заново. Повторное открытие показывает исходный спектр | SpectrogramEndToEndTest.clearingMetadataWhileAHeaderIsPendingKeepsDatabaseDeletedUntilNextOpen |
| P2 | При 502 всплесках видно предупреждение об ограничении списка. После поворота доступно сильнейшее событие в конце записи | SpectrogramEndToEndTest.searchLimitIsVisibleAndStrongestLateBurstCanStillBeOpened |
| P2 | После пересоздания открытый список вариантов сортировки сохраняет текущий порядок и выбор файла | SpectrogramEndToEndTest.pickerSortDialogRestoresTheCheckedOrderWithoutOpeningFileDetails |
| P2 | Переключение между каналами и кэВ меняет режим числовой клавиатуры. Сохраняются знак, арабские цифры и десятичный разделитель | SpectrogramEndToEndTest.bandKeyboardFollowsUnitSwitchAndAcceptsLocalizedDigitsWithoutDroppingTheSign |
| P2 | Двойное касание при неизвестном значении шкалы восстанавливает корневую шкалу и цвет строки после пересоздания | SpectrogramEndToEndTest.unsupportedScaleDoubleTapFallsBackToSquareRootAndRepaintsRow |
| P2 | Флажки меню, подписи и компактные разрывы при повороте | SpectrogramEndToEndTest.menuIconsAvailabilityAndCompactGapsSurviveRotation |
| P2 | Двойное касание шкалы и сохранение выбора | SpectrogramEndToEndTest.doubleTapCyclesScaleAndPersistsIt |
| P2 | Ручные пределы цвета, подтверждение и отмена | SpectrogramEndToEndTest.manualColorLimitsValidateCommitAndCancelWithoutLosingPrecision |
| P2 | Ползунки цвета и возврат к сохранённым пределам | SpectrogramEndToEndTest.colorKnobsClampAndCancelRestoresCommittedValues |
| P2 | Подписи оси скорости, сброс и выбор пика | SpectrogramEndToEndTest.rateAxisDraftValidationResetAndTapSelectExactPeak |
| P2 | Предпросмотр палитры и шкалы с отменой и подтверждением | SpectrogramEventsTest.displayPreviewSurvivesRotationAndCancelsAllModes |
| P2 | Экспорт без калибровки возвращает точную причину, сохраняет выбор и не создаёт пустой документ | SpectrogramEndToEndTest.uncalibratedSelectionReportsTheCauseAndDoesNotCreateAnEmptyFile |
| P2 | Пустые границы цветовой шкалы отклоняются, разовая подгонка сохраняет ручные пределы при повороте | SpectrogramEndToEndTest.fitOnceRejectsBlankLimitsAndPreservesManualRangeOnRotation |
| P2 | Стандартное меню Android до и после открытия записи с координатами, выбор интервала, скрытие графиков, компактная шапка настроек и возврат стрелкой, карта и выход с сохранением файла | SpectrogramEndToEndTest.optionsMenuEnablesRangeAndMapOnlyAfterOpeningLocatedRows |
| P2 | Границы интервала, локальная и недоступная рабочие папки, сохранение имени и одновременное закрытие настроек и просмотра | SpectrogramEndToEndTest.recordingSettingsClampIntervalAndCloseTogetherAfterTheFolderIsLost |
| P2 | На пустом экране выбираются палитра и шкала без числовых границ. После открытия записи появляются поля и применяются выбранные настройки | SpectrogramEndToEndTest.emptyPlotOffersPaletteAndScaleWithoutRateControlsBeforeFirstOpen |
| P0 | Исчезновение исходника при открытом диалоге не оставляет временной копии, после возврата файла повтор открывает 259 строк | SpectrogramRecoveryUiTest.missingRecoverySourceFailsWithoutResidueAndSucceedsAfterRestore |
| P0 | Конфликт при публикации сохраняет чужую ссылку и соседнюю запись, после освобождения имени повтор открывает полную копию | SpectrogramRecoveryUiTest.recoveryPublishConflictPreservesForeignLinkAndAllowsRetry |
| P1 | Замена TXT при активном фильтре обновляет предпросмотр, после поворота открывается новый файл | SpectrogramEndToEndTest.changedLegacyTxtUnderFilterUpdatesPreviewAndOpensReplacementAfterRotation |
| P1 | Превращение TXT в одиночный спектр снимает выбор под фильтром и позволяет открыть другую запись после поворота | SpectrogramEndToEndTest.legacyTxtBecomingStandaloneDropsSelectionDuringFilterAndOpensAnotherAfterRotation |
| P1 | При изменении метки времени SAF выбранная новая версия ASWF сохраняется после фильтрации и поворота | SpectrogramEndToEndTest.changingSafStampKeepsSelectedNativeReplacementThroughFilterAndRotation |
| P1 | Правка и сброс фильтров поиска сохраняют ожидаемые границы при повторном открытии | SpectrogramScreenTest.searchDialogEditsResetFiltersAndRangeAcrossReopen |
| P1 | Диалог поиска проверяет пользовательский разрыв, отмену и сброс при повторном открытии | SpectrogramScreenTest.searchDialogValidatesCancelsAndResetsCustomGapAcrossReopen |
| P2 | После пересоздания настроек возврат стрелкой сохраняет изменённое имя записи | SpectrogramStartupTest.settingsHomeSavesEditedRecordingNameAfterRecreation |
| P1 | После отмены растяжения и малого жеста сжатие возвращает исходный масштаб, строка и оба значения спектра под пальцами сохранены | SpectrogramZoomTest.cancelVisibleIntervalPreviewThenReturnToNativePitchAtSameFocus |
| P0 | Отказ при чтении второго файла SAF освобождает копии, прежний срез экспортируется, после повтора читаются обе части | SpectrogramEndToEndTest.multiSafReadFailureRollsBackCopiesAndReopensBothFiles |
| P0 | После отказа первого резервирования запись завершается и сохраняется под выбранным именем в одном файле | SpectrogramRecordingRegressionTest.failedFirstReservationPublishesExactlyOneCompleteFallbackRecording |
| P1 | Сбой при закрытии журнала прямой записи оставляет читаемый завершённый файл и одно сообщение об ошибке | SpectrogramRecordingRegressionTest.failedDirectCloseJournalReportsOnceWithoutLosingCompleteFile |
| P1 | Устаревший диалог операций с выделениями не очищает новый архив, после повторного выбора работают перенос среза в фон и очистка | SpectrogramScreenTest.regionOptionsIgnoreChangedSourceOrSelectionAndAllowRetry |
| P1 | Без настроенной рабочей папки выбор записи показывает локальные файлы устройства | SpectrogramDeviceTest.openPickerShowsDeviceFilesWithoutAConfiguredFolder |
| P0 | Отказ регистрации продолжения оставляет завершённую запись без ложного восстановления и разрешает повторное продолжение | SpectrogramDirectTest.failedContinuationRegistrationDoesNotReopenCompletedJournal |
| P1 | Отмена повторного поиска через заголовок сохраняет результаты предыдущего поиска | SpectrogramEventsTest.searchHeaderCancelDuringRetryRestoresVisibleResults |
| P1 | Открытие события из устаревшего поиска не меняет новый архив и позволяет искать в нём | SpectrogramEventsTest.staleSearchResultAfterArchiveReplacementCannotOpenOldEvent |
| P0 | После восстановления журнала продолжения готовый оригинал публикуется отдельно, новая копия остаётся доступной для восстановления | SpectrogramInterruptedPublicationTest.coldResumePublishesCompletedOriginalSeparatelyFromInterruptedCopy |
| P1 | Повтор при занятом провайдере сохраняет исходник и единственную публикацию | SpectrogramInterruptedPublicationTest.retryWhilePublicationFinishingSkipsQueueAndKeepsOriginalIntact |
| P0 | Для другого архива той же серии и расширенных границ фон пересчитывается. Поворот сохраняет разность, скрытие фона отключает её, повторное включение использует актуальный диапазон. | SpectrogramScreenTest.replacementWithSameSeriesIdRecomputesDifferenceFromNewBackground |
| P1 | Устаревший диалог интервала не меняет выделение, режим рисования, границы и масштаб окна нового архива | SpectrogramScreenTest.staleIntervalActionsLeaveReplacementSelectionIntact |
| P0 | Закрытие предыдущих частей снимает пересекающий их срез и сохраняет фон и продолжение записи | SpectrogramSessionTest.closeCompletedDropsFinishedSelectionAndKeepsRecordingTail |
| P1 | При закрытии предыдущих частей поиск закрывается, срез текущей записи остаётся, пересекающий границу фон снят | SpectrogramSessionTest.closeCompletedPreservesCurrentSelectionAndClosesSearch |
| P1 | Устаревший пункт закрытия предыдущих частей не меняет подменивший запись архив | SpectrogramSessionTest.staleCloseCompletedMenuActionLeavesReplacementArchiveIntact |
| P1 | Подтверждение выбора графика дозы сохраняет набор кривых и не вызывает редактор полосы | SpectrogramAndroidCoverageTest.chartsChooserKeepsMaskWithoutBandEditCallback |
| P1 | Выбор файла в подпапке и возврат в корень открывают обе локальные записи в порядке времени | SpectrogramEndToEndTest.localFolderPickerNavigatesIntoSubdirectoryAndBackToOpenRecording |
| P1 | Выход из папки отменяет чтение заголовка TXT, при повторном входе файлы доступны | SpectrogramEndToEndTest.leavingFolderDuringSlowTextReadCancelsHeadersAndReopensItsFiles |
| P2 | Закрытая сортировка не открывается снова при пересоздании списка | SpectrogramEndToEndTest.dismissedSortDialogDoesNotReturnAfterPickerRecreation |
| P0 | Устаревшие строки подпапки после изменения документов недоступны, запись в корне открывается | SpectrogramEndToEndTest.staleRowsAfterProviderChangesInsideFolderCannotBeSelectedAndRootStillOpensRecording |
| P1 | Новый хвост в широком окне результатов сохраняет предупреждение и возможность повторить поиск | SpectrogramEventsTest.searchWideResultsWithNewTailKeepUpdatedNoticeAndOfferFreshSearch |
| P1 | Поворот восстанавливает выбор паузы между событиями и позволяет применить интервал | SpectrogramEventsTest.searchGapChooserReopensAfterRotationAndAppliesInterval |
| P1 | Серия раскрывается, сворачивается и снова раскрывается. После навигации и пересоздания экрана возврат к результатам выделяет текущее событие | SpectrogramEventsTest.searchRevealsCurrentMemberAfterSeriesEventNavigation |
| P0 | После смены архива переход к пику из старого диалога не открывает устаревшее событие | SpectrogramEventsTest.staleSearchPeakAfterArchiveReplacementCannotOpenOldEvent |
| P0 | При развороте жеста на краю страницы изменение ширины не возвращает окно к прежней цели прокрутки | SpectrogramNavigationTest.reversePanWhilePageLoadPendingClearsForwardOverflow |
| P1 | Временное исчезновение графика и две смены ширины сохраняют прокрутку с точностью до пикселя | SpectrogramNavigationTest.collapsedPlotWaitsAndKeepsSubRowPanAcrossTwoWidthChanges |
| P1 | Отмена прокрутки при нулевой высоте исключает позднюю подмену страницы после восстановления размеров | SpectrogramNavigationTest.cancelledPanCannotPublishAfterCollapsedPlotReopens |
| P1 | Отмена перемещения цветового порога возвращает исходные границы, отпускание фиксирует итоговую координату | SpectrogramUiCoverageTest.colorRangeBarCancelRestoresAndReleaseCommits |
| P1 | Второе касание шкалы отменяет жест и позволяет задать новый порог | SpectrogramUiCoverageTest.colorRangeBarMultiPointerCancelsActiveDrag |
| P0 | Восстановление документа SAF создаёт завершённую копию и сохраняет исходник | SpectrogramRecoveryUiTest.documentRecoveryCopiesCompletedRecordingAndPreservesOriginal |
| P0 | Повреждение после показа диалога не оставляет копий, после возврата исходных байтов повтор проходит | SpectrogramRecoveryUiTest.sourceDamagedAfterPromptFailsWithoutResidueAndSucceedsAfterRestore |
| P1 | Кнопка без выделения открывает ввод интервала, очистка последнего видимого выделения скрывает панель и сохраняет настройку | SpectrogramScreenTest.previewToggleAndClearingLastVisibleSelectionControlPanelAndPrefs |
| P1 | Пересоздание экрана сохраняет окно без выделения, затем границы фона и открытый предпросмотр | SpectrogramScreenTest.recreateRestoresPlainViewportAndPersistedPreviewSelection |
| P1 | Отмена, пока провайдер перечисляет документы, закрывает окно. Запоздалый результат не заменяет список корня, повторное открытие папки показывает её файлы. | SpectrogramEndToEndTest.cancellingWhileProviderListsFolderCannotReopenItOrReplaceNextListing |
| P0 | После открытия ASWF и выделения строки отказ при исчезновении локальной серии, пустом выборе или подмене файла на TXT сохраняет запись, выделение и доступ к экспорту после пересоздания экрана. | SpectrogramDeviceTest.disappearedLocalSeriesAndWrongFormatCannotReplaceOpenRows |
| P0 | На сгруппированной странице ошибка проверки середины ASWF заменяет показанные кривые сообщением об ошибке, которое сохраняется после повторного открытия панели. Границы сохранены, экспорт запрещён, при повторном открытии оригинала снова видны точные значения обеих кривых. | SpectrogramEndToEndTest.failedVerificationDropsGroupedPreviewAndReopenRestoresExactValues |
| P1 | Кнопка повтора остаётся после удаления одной из двух публикаций и пересоздания экрана, скрывается при пустой очереди и блокируется до окончания повтора. Посторонние записи не отправляются. | SpectrogramScreenTest.settingsRetryTracksPendingPublicationBroadcastsAndRetry |
| P1 | Устаревший ответ не меняет интервал после правки любой границы, закрытия или повторного открытия. Проверены разрыв, потеря файла и успешное повторение после восстановления. | SpectrogramEventsTest.staleChangedTimeColumnsAreIgnoredAndBoundaryErrorsAllowRetry |
| P1 | Поиск завершается при закрытом окне и после повторного открытия показывает результат с действиями редактирования и нового поиска. | SpectrogramAndroidCoverageTest.deferredSearchSuccessRestoresAfterDetachedWindowRebind |
| P1 | Закрытие окна отменяет выдачу устаревшего результата поиска. После отложенной ошибки доступны сообщение и повторный поиск. | SpectrogramAndroidCoverageTest.deferredStaleAndFailedSearchResultsRespectClosedWindow |
| P1 | При наличии локальной записи после обновления заголовка в подпапке и пересортировки по времени список сохраняет первый видимый файл, смещение и отметку, кнопка открытия возвращает выбранный URI | SpectrogramStorageTest.scrolledPickerPreservesFirstVisibleFileAndSelectionAcrossAsyncResort |
| P1 | При наличии локальной записи выбор порядка по имени и частичная прокрутка сохраняются при обновлении заголовка, открывается отмеченная запись | SpectrogramStorageTest.userChosenNameSortAndPartialScrollSurviveAsyncHeaderUpdate |
| P1 | Шесть часов без роста дают пустой результат без предупреждения о нехватке данных, в том числе при повороте | SpectrogramEndToEndTest.sixQuietHoursGiveAnEmptyGrowthResultWithoutInsufficientDataWarning |
| P1 | После перехода фокуса в развёрнутое сравнение его кнопка сохраняет только фон один раз и возвращает к тем же кривым | SpectrogramEndToEndTest.expandedBackgroundOnlyExportsTheOriginalIntervalOnce |
| P1 | После перехода фокуса в развёрнутое сравнение его кнопка сохраняет только сигнал один раз и возвращает к тем же кривым | SpectrogramEndToEndTest.expandedSignalOnlyExportsTheOriginalIntervalOnce |
| P0 | После отпускания пальца при временном схлопывании графика новый срез 20–32 открывается в предпросмотре и сохраняется при повороте | SpectrogramEndToEndTest.sliceAfterPinchReleaseInCollapsedPlotSurvivesRotation |
| P1 | Переключение рисования с сигнала на фон и обратно не создаёт интервал. После рисования сигнала меню показывает правильные строки и отмена сохраняет выбор. | SpectrogramEndToEndTest.armedSignalSwitchesToBackgroundAndBackWithoutExtraIntervalAndOpensSelectedMenu |
| P1 | Открытие ASWF через SAF с последней меткой в начале эпохи, выбор средней строки в числовых полях, доступность экспорта и сохранение среза после поворота. | SpectrogramEndToEndTest.zeroArchiveEndOpensRowEditorAndAppliesAnInnerSelection |
| P1 | Открытие ASWF через SAF и выбор по часам через нулевую метку внутри архива дают точные границы среза и доступный экспорт. | SpectrogramEndToEndTest.clockSelectionCanCrossAnInteriorEpochTimestamp |
| P1 | В режиме разности перетаскивание с левого края регулирует единственный предел. Границы остаются симметричны после подтверждения и повторного открытия шкалы. | SpectrogramEndToEndTest.draggingFromLeftInDifferenceModeChangesTheSingleSymmetricLimit |
| P1 | Безымянная папка SAF имеет читаемую локализованную подпись и открывается по ID, строки без ID пропускаются. Проверено содержимое вложенного ASWF. | SpectrogramEndToEndTest.safFolderWithoutDisplayNameRemainsAccessibleAndSkipsMissingIds |
| P0 | При повороте подтверждение очистки восстанавливается во время записи. Когда очередь опустела, поворот сохраняет обе части без повторной очистки. Явное закрытие без выделения оставляет хвост доступным для записи и публикации. | SpectrogramEndToEndTest.rotatingClearAfterWriterDrainsKeepsBothFilesUntilExplicitClose |
| P0 | Завершение поиска от прежней записи закрывает старое окно и сохраняет выделение в новой записи. | SpectrogramEventsTest.pendingSearchAfterArchiveReplacementClosesOnCompletionAndKeepsNewSession |
| P1 | Повторное сравнение использует другое событие. После замены архива команда старого сравнения не меняет новый выбор. | SpectrogramEventsTest.repeatedComparisonUsesAnotherEventAndStaleCompareAfterReplacementClosesSearch |
| P1 | После отключения экрана результат импорта TXT доставляется восстановленной Activity ровно один раз. Обе строки и метаданные сохранены в ASWF v8, исходный файл не изменён. | SpectrogramDeviceTest.deferredTxtConversionPublishesOnceOnRestoredScreen |
| P1 | Команда из останавливаемого при повороте окна сравнения не меняет выбранный режим. | SpectrogramScreenTest.comparisonModeRespectsActiveDisplay |
| P0 | Если имя занято после резервирования, импорт не меняет чужую запись и не регистрирует её для публикации. | SpectrogramPublicationRetryTest.conversionCollisionPreservesForeignBytesAndDropsReservation |
| P0 | Если результат конвертации исчез до публикации, загрузчик завершает запрос один раз, снимает резерв имени и сохраняет исходный TXT. | SpectrogramPublicationRetryTest.missingConversionStageReleasesTheReservedName |
| P0 | После замены выбранной записи папкой с тем же именем обновление оставляет только второй файл и его предпросмотр. Если обе записи стали папками, открыть их нельзя. | SpectrogramMetadataCacheTest.pickerDropsSelectedFileReplacedByDirectory |
| P1 | Изменение размера архива после повторного поиска требует нового чтения событий. | SpectrogramEventsTest.failedSearchAndGrownArchiveWithChangedGapKeepFreshSearchState |
| P1 | Для двух групп событий открывается выбранная. Смена фильтра и отмена выбора разрыва сохраняют состояние результатов. | SpectrogramEventsTest.twoBurstSeriesRevealFilterAndRestoredGapChooserKeepResultsState |
| P1 | Поворот сохраняет открытый поиск для той же записи. После закрытия, очистки или смены архива прежний поиск не появляется. | SpectrogramScreenTest.searchRestoreRequiresCurrentArchiveForRecreate |
| P1 | Повторный тап убирает пробу. Выделение интервала и устаревшие координаты не открывают новую пробу. | SpectrogramUiCoverageTest.delayedChartTapRepeatsProbeYieldsToSliceAndStaysOnItsPage |
| P1 | Повторный клик по старой строке перехода на уровень вверх не пропускает папку и не удаляет корень. Пользователь снова может спуститься в выбранную папку. | SpectrogramMetadataCacheTest.repeatedParentRowCannotSkipFoldersOrRemoveRoot |
| P1 | При замене папки файлом запоздалое нажатие игнорируется. После обратной замены выбранную запись нельзя открыть до окончания обновления списка. | SpectrogramMetadataCacheTest.nativeSelectionWaitsForRefreshAndRejectsChangedFolderTap |
| P0 | После ошибки или исключения при снятии резерва импорт сохраняет причину отказа. При перезапуске очередь принимает только опубликованный файл, сохраняя чужой ASWF. | SpectrogramPublicationRetryTest.failedRollbackDoesNotQueueForeignConversionAfterRestart |
| P1 | Экспорт одного фона из полноэкранного сравнения после поворота создаёт ровно один файл. При чтении совпадают отсчёты, калибровка, имя, время и границы выделения. | SpectrogramEndToEndTest.fullScreenBackgroundOnlyExportAfterRotationWritesOneVerifiedRange |
| P1 | Подтверждение касания сохраняет пробу на обновлённом снимке той же ячейки. Смена архива или столбца при неизменной строке блокирует устаревшую пробу. | SpectrogramUiCoverageTest.delayedProbeRequiresSameArchiveAndColumnButAcceptsRefreshedRows |
| P1 | У всплеска ASWF есть точное начало в TLV 5, но нет конца. Карточка сообщает о неизвестном времени, а открытие ведёт к правильной строке. | SpectrogramEventsTest.burstWithKnownStartAndMissingEndShowsUnknownTimeAndOpensItsRow |
| P1 | Переполнение нижней границы шкалы пиков оставляет прежнюю шкалу и ошибку именно в поле минимума. Исправленные границы применяются. | SpectrogramScreenTest.peakAxisRejectsOverflowingLowerBoundThenAppliesCorrectedRange |
| P1 | В локальной папке двоеточие в имени и на конце остаётся в заголовке при входе и возврате. Битая ссылка с расширением ASWF отсутствует в списке. | SpectrogramMetadataCacheTest.pickerPreservesColonsInLocalFolderNamesAndIgnoresDanglingLinks |
| P1 | Двойной запрос папки и запоздалое обновление не возвращают скрытый список поверх системного выбора. После отмены устаревшие кнопки не запускают новый запрос. Запоздалый выбор в закрытом меню сортировки игнорируется после возврата, замены меню и отмены. Действующее меню меняет порядок. | SpectrogramMetadataCoverageTest.latePickerCallbacksCannotReopenHiddenOrCancelledFolderChooser |
| P1 | Зонд группы проверяет обе границы перед выбором и принадлежность тому же архиву перед переходом. | SpectrogramUiCoverageTest.groupedProbeRequiresBothEndsBeforeSelectingAndTheSameSourceBeforeNavigating |
| P1 | После потери доступа к файлу во время выбора строк пересоздание экрана сохраняет старую страницу. Повторный выбор после восстановления открывает строки 151–154. | SpectrogramNavigationTest.unavailableIntervalKeepsPageAcrossRecreationAndCanBeRetried |
| P0 | Во время проверки архива повторное нажатие «Сохранить», открытие другого файла и возврат на экран оставляют один экспорт с точными границами исходного сигнала. | SpectrogramEndToEndTest.delayedExportIgnoresRepeatedSaveAndOpenAcrossStopAndResume |
| P1 | При снятом флажке фонового файла оба выделения остаются на экране, на диске появляется только спектр сигнала. | SpectrogramEndToEndTest.uncheckingBackgroundInExportDialogKeepsBothSelectionsButWritesOnlySignal |
| P1 | Экспорт при остановленном экране сохраняет строки 2–61, после возврата виден тот же интервал без старого индикатора. | SpectrogramEndToEndTest.exportFinishesWhileViewerIsStoppedAndResumesWithoutStaleProgress |
| P1 | Частично скрытая строка «вверх», исчезновение верхней папки и обновление во время прокрутки сохраняют путь и актуальный список. | SpectrogramMetadataCacheTest.pickerRefreshHandlesClippedParentAndDeletedAnchorDuringFling |
| P1 | Касание соседней строки перемещает пробу. После перехода на другую страницу того же архива и пересоздания экрана прежнее окно пробы не открывается. | SpectrogramUiCoverageTest.tappingAnotherRowMovesProbeAndRecreationDropsAnOffPageProbeSheet |
| P2 | Если отличается только верхняя граница энергии, форма сохраняет запрос 0–33,5 кэВ и отдельно показывает фактические границы каналов. | SpectrogramEndToEndTest.energyNoteReportsOnlyTheDisplayedUpperBoundChangingAfterChannelRounding |
| P1 | «Назад» сначала закрывает пробу, затем отменяет незавершённое выделение. Отпускание пальца не применяет отменённый интервал, следующий жест выделяет строки 20–32. | SpectrogramEndToEndTest.backClearsTheProbeThenCancelsAnInProgressSliceWithoutClosingTheRecording |
| P1 | При выделении только фона кнопка возвращает видимый фон либо открывает выбор сигнала для скрытого фона. Повторный показ сохраняет оба диапазона. | SpectrogramEndToEndTest.previewToggleDistinguishesVisibleAndHiddenBackgroundWithoutSignal |
| P2 | Экспорт отдельного файлового окна без архива использует смещение исходных строк и отклоняет сохранение после смены идентификатора записи. | SpectrogramEndToEndTest.standaloneWindowExportsOriginalRowsAndRejectsAnObsoleteNameDialog |
| P0 | После остановки записи доступно подтверждение закрытия. Пока завершается работа очереди, подтверждение оставляет архив, количество строк и файл хвоста без изменений. | SpectrogramSessionTest.writerQueuedAfterClosePromptProtectsStoppedLiveSeries |
| P1 | Просмотр идущей записи без автопрокрутки сохраняет первую строку истории. При возврате с автопрокруткой последняя строка соответствует третьей строке второго файла. | SpectrogramSessionTest.activeSeriesKeepsDetachedHistoryUntilFollowIsRestoredOnResume |
| P0 | Закрытие старого экрана спектрограммы оставляет на новом экране окно экспорта и рабочую отмену без сохранения файла. | SpectrogramEndToEndTest.closingOlderViewerCannotDismissActiveExportOrStealCancel |
| P0 | Второй экран продолжает начатый экспорт. После отмены и возврата запоздалое нажатие старой кнопки не прерывает новое сохранение, содержимое файла соответствует выбранным строкам. | SpectrogramEndToEndTest.exportMovesToSecondViewerAndLateCancelCannotAbortNextSave |
| P1 | После закрытия поиска и открытия короткого файла старое действие пика не меняет выбранную запись. Новый поиск выделяет последнюю строку короткого файла. | SpectrogramEndToEndTest.reopeningAfterPeakSearchIgnoresTheOldResultAndUsesNewRows |
| P0 | Меню над старым кадром не позволяет закрыть части новой записи. После обновления экрана повторное открытие меню оставляет только текущий файл. | SpectrogramSessionTest.menuCannotClosePartsOfAnArchiveThatHasNotReachedTheScreen |
| P0 | На закреплённой странице подтверждение очистки учитывает смену текущего файла до появления первой строки, даже когда число строк не изменилось. | SpectrogramSessionTest.clearConfirmationWaitsForTheNewEmptyTailOnAHeldPage |
| P1 | Жест над незагруженными строками не меняет масштаб следующего файла. После смены записи выделение и экспорт используют новые строки. | SpectrogramEndToEndTest.releasingAPinchOverUnloadedRowsCannotZoomTheNextRecording |
| P1 | Очередь кликов при расчёте точного среза не открывает сохранение. После расчёта выгружается точный спектр. | SpectrogramEndToEndTest.queuedExportClickDuringPendingPreviewIsIgnoredUntilExactSumFinishes |
| P1 | Выбранный полный интервал, рассчитанный после ухода с экрана, виден при возврате без прежнего увеличения. | SpectrogramEndToEndTest.fullIntervalResolvedWhileStoppedAppliesOnReturn |
| P1 | Экспорт среза заканчивается после закрытия последнего окна. Файл содержит выбранные строки, диалог больше не появляется. | SpectrogramEndToEndTest.exportFinishesAfterTheLastViewerIsDestroyed |
| P1 | Для разных калибровок фон по умолчанию отключён. Экспорт сохраняет только сигнал и не меняет выделения. | SpectrogramEndToEndTest.incompatiblePairLeavesBackgroundUncheckedAndSavesSignal |
| P1 | Явное включение фона сохраняет сигнал и фон в двух файлах с соответствующими калибровками. | SpectrogramEndToEndTest.incompatiblePairExportsBothSeparateSpectraWhenBackgroundRechecked |
| P1 | Два поворота во время экспорта из второго окна сохраняют черновик первого. После возврата имя восстановлено, повторный файл создаётся только по команде. | SpectrogramEndToEndTest.exportDraftSurvivesRotationDuringAnotherViewersSave |
| P1 | После отмены экспорта из второго окна отложенный черновик не закрывает новое меню. | SpectrogramEndToEndTest.newMenuReplacesPendingDraftWhenAnotherViewersSaveIsCancelled |
| P1 | После отмены экспорта отложенный черновик не закрывает новый поиск событий. | SpectrogramEndToEndTest.searchReplacesPendingDraftAfterExportCancellation |
| P1 | После отмены экспорта отложенный черновик не перекрывает новое полноэкранное сравнение. | SpectrogramEndToEndTest.fullComparisonReplacesPendingDraftAfterExportCancellation |
| P1 | Во время увеличения из живой страницы вытеснена опорная строка. Отпускание пальцев сохраняет масштаб, данные хвоста и полную запись ASWF. | SpectrogramEndToEndTest.evictingPinchPivotFromLiveTailKeepsScaleAndRemainingRows |
| P1 | Выделение сигнала при выбранном фоне сохраняет режим кривых и не открывает сравнение. Автоматическая подсказка полосы отсутствует. | SpectrogramScreenTest.selectingSignalKeepsTheComparisonModeWithoutOpeningAComparison |
