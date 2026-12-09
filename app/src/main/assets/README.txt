habit_predictor.tflite
----------------------
Habit-completion model loaded by TfliteHabitPredictor via:
  FileUtil.loadMappedFile(context, "habit_predictor.tflite")

I/O contract (HabitPredictionFeatureSchema v2):
  - Input:  float32[1, 49]  (7 days x 6 history features + 7 target weekday one-hot)
  - Output: float32[1, 1]  (probability in [0, 1])

habit_predictor_metadata.json
-----------------------------
Required sidecar read at load time. Must match app schema (version 2, dimension 49,
minHistoryDays 7) and provide decisionThreshold in (0, 1). TfliteHabitPredictor uses
that threshold for predictedComplete.

TfliteHabitPredictor falls back to moving-average logic (strategy name
TfliteHabitPredictor(Fallback)) when the model or metadata is missing or incompatible,
or when history has fewer than 7 days.

Retrain from a phone export:
  pip install -r tools/requirements.txt
  python3 tools/train_habit_predictor.py --csv ~/Downloads/habit_prediction_train.csv
Retraining overwrites both files here and changes every device evaluation table;
see tools/TRAINING.md and docs/PIPELINE_OVERVIEW.md.
