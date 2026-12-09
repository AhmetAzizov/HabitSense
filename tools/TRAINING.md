# Training `habit_predictor.tflite` (schema v2)

## Export training data (device)

Seeds **1–20**, calendar **2026-01-01..2026-12-31**, ENRICHED (disjoint from evaluation seeds 101–110).

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.azizov.habitsense.HabitPredictionTrainingExportInstrumentedTest \
  com.azizov.habitsense.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train.csv ~/Downloads/
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train_metadata.json ~/Downloads/
```

The CSV includes `timeline_id` and 49 feature columns. The sidecar metadata must match: `featureSchemaVersion` 2, `featureDimension` 49, `minHistoryDays` 7.

## Python setup

```bash
pip install -r tools/requirements.txt
python3 -m unittest discover -s tools/tests
```

## Train (60/20/20 date split)

Validation chooses the decision threshold; reported metrics use the held-out **test** dates.

```bash
python3 tools/train_habit_predictor.py --csv ~/Downloads/habit_prediction_train.csv
```

Defaults write:

| Output | Path |
|--------|------|
| Model | `app/src/main/assets/habit_predictor.tflite` |
| Metadata | `app/src/main/assets/habit_predictor_metadata.json` |
| Report | `tools/reports/habit_predictor_training_report.json` |

Rebuild/install the app so `TfliteHabitPredictor` loads the new asset and threshold.

## Fairness check: MovingAverage with a tuned threshold (evaluation only)

```bash
python3 tools/evaluate_moving_average_threshold.py --csv ~/Downloads/habit_prediction_train.csv
```

Uses the same date split and `choose_threshold` as training, on MovingAverage's probabilities, and writes `tools/reports/moving_average_threshold_report.json`. It does not need TensorFlow and never touches the model, its metadata, or the training report. Its MovingAverage-at-0.5 rows must equal the training report's; if they differ, the split or CSV changed. Results and interpretation: `docs/PIPELINE_OVERVIEW.md` (threshold ablation).
