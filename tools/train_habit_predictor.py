#!/usr/bin/env python3
"""
Train habit_predictor.tflite from HabitSense exported CSV (schema v2, 49 features).

Install: pip install -r tools/requirements.txt
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from pathlib import Path

import numpy as np
import tensorflow as tf

from habit_metrics import (
    choose_threshold,
    moving_average_probability,
    prediction_metrics,
    time_based_split,
)

FEATURE_DIM = 49
EXPECTED_SCHEMA_VERSION = 2
MIN_HISTORY_DAYS = 7
ID_COLUMNS = ("target_date", "timeline_id", "habit_id", "label")

REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_OUTPUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "habit_predictor.tflite"
DEFAULT_METADATA_OUTPUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "habit_predictor_metadata.json"
DEFAULT_REPORT = REPO_ROOT / "tools" / "reports" / "habit_predictor_training_report.json"


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Train HabitSense habit_predictor.tflite from export CSV.")
    parser.add_argument("--csv", type=Path, required=True)
    parser.add_argument(
        "--metadata",
        type=Path,
        default=None,
        help="Path to *_metadata.json (default: next to CSV)",
    )
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--metadata-output", type=Path, default=DEFAULT_METADATA_OUTPUT)
    parser.add_argument("--report", type=Path, default=DEFAULT_REPORT)
    parser.add_argument("--val-fraction", type=float, default=0.2)
    parser.add_argument("--test-fraction", type=float, default=0.2)
    parser.add_argument("--epochs", type=int, default=60)
    parser.add_argument("--batch-size", type=int, default=64)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--learning-rate", type=float, default=1e-3)
    return parser.parse_args()


def load_metadata(metadata_path: Path) -> dict:
    if not metadata_path.exists():
        print(f"Metadata not found: {metadata_path}", file=sys.stderr)
        sys.exit(1)
    return json.loads(metadata_path.read_text(encoding="utf-8"))


def validate_metadata(metadata: dict) -> None:
    if metadata.get("featureSchemaVersion") != EXPECTED_SCHEMA_VERSION:
        print("featureSchemaVersion must be 2", file=sys.stderr)
        sys.exit(1)
    if metadata.get("featureDimension") != FEATURE_DIM:
        print(f"featureDimension must be {FEATURE_DIM}", file=sys.stderr)
        sys.exit(1)
    if metadata.get("minHistoryDays") != MIN_HISTORY_DAYS:
        print(f"minHistoryDays must be {MIN_HISTORY_DAYS}", file=sys.stderr)
        sys.exit(1)


def load_dataset(csv_path: Path, expected_feature_names: list[str]) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    with csv_path.open(newline="", encoding="utf-8") as handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None:
            print("CSV has no header", file=sys.stderr)
            sys.exit(1)
        header = list(reader.fieldnames)
        for col in ID_COLUMNS:
            if col not in header:
                print(f"CSV missing column {col}", file=sys.stderr)
                sys.exit(1)
        feature_names = [name for name in header if name not in ID_COLUMNS]
        if feature_names != expected_feature_names:
            print("CSV feature columns do not match metadata featureNames", file=sys.stderr)
            sys.exit(1)

        features: list[list[float]] = []
        labels: list[float] = []
        dates: list[str] = []
        for row in reader:
            dates.append(row["target_date"])
            labels.append(float(row["label"]))
            features.append([float(row[name]) for name in feature_names])

    x = np.asarray(features, dtype=np.float32)
    y = np.asarray(labels, dtype=np.float32).reshape(-1, 1)
    dates_arr = np.asarray(dates)
    return x, y, dates_arr


def build_model(input_dim: int) -> tf.keras.Model:
    inputs = tf.keras.Input(shape=(input_dim,), dtype=tf.float32, name="features")
    x = tf.keras.layers.Dense(64, activation="relu")(inputs)
    x = tf.keras.layers.Dropout(0.1)(x)
    x = tf.keras.layers.Dense(32, activation="relu")(x)
    outputs = tf.keras.layers.Dense(1, activation="sigmoid", name="probability")(x)
    return tf.keras.Model(inputs=inputs, outputs=outputs)


def tflite_predict(model_bytes: bytes, x: np.ndarray) -> np.ndarray:
    interpreter = tf.lite.Interpreter(model_content=model_bytes)
    input_index = interpreter.get_input_details()[0]["index"]
    output_index = interpreter.get_output_details()[0]["index"]
    interpreter.resize_tensor_input(input_index, [len(x), FEATURE_DIM])
    interpreter.allocate_tensors()
    interpreter.set_tensor(input_index, x.astype(np.float32))
    interpreter.invoke()
    out = interpreter.get_tensor(output_index).reshape(-1)
    return out


def metrics_at_threshold(y: np.ndarray, prob: np.ndarray, threshold: float) -> dict:
    y_flat = y.reshape(-1)
    pred = prob.reshape(-1) >= threshold
    return prediction_metrics(y_flat, prob.reshape(-1), pred)


def main() -> int:
    args = parse_args()
    if not args.csv.exists():
        print(f"CSV not found: {args.csv}", file=sys.stderr)
        return 1

    metadata_path = args.metadata or args.csv.with_name(args.csv.stem + "_metadata.json")
    metadata = load_metadata(metadata_path)
    validate_metadata(metadata)
    feature_names = metadata["featureNames"]
    timeline_ids = metadata.get("timelineIds", [])

    tf.keras.utils.set_random_seed(args.seed)
    tf.config.experimental.enable_op_determinism()

    x, y, dates = load_dataset(args.csv, feature_names)
    split = time_based_split(dates, args.val_fraction, args.test_fraction)
    train_m = split["train"]
    val_m = split["validation"]
    test_m = split["test"]

    x_train, y_train = x[train_m], y[train_m]
    x_val, y_val = x[val_m], y[val_m]
    x_test, y_test = x[test_m], y[test_m]

    print(
        f"Rows train={len(x_train)} val={len(x_val)} test={len(x_test)} | "
        f"dates train={split['dates']['train'][2]} val={split['dates']['validation'][2]} "
        f"test={split['dates']['test'][2]}"
    )

    model = build_model(FEATURE_DIM)
    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=args.learning_rate),
        loss="binary_crossentropy",
    )
    callbacks = [
        tf.keras.callbacks.EarlyStopping(
            monitor="val_loss",
            mode="min",
            patience=6,
            restore_best_weights=True,
        )
    ]
    history = model.fit(
        x_train,
        y_train,
        validation_data=(x_val, y_val),
        epochs=args.epochs,
        batch_size=args.batch_size,
        verbose=1,
        callbacks=callbacks,
    )
    epochs_run = len(history.history["val_loss"])
    best_epoch = int(np.argmin(history.history["val_loss"]) + 1)

    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    model_bytes = converter.convert()

    interpreter = tf.lite.Interpreter(model_content=model_bytes)
    interpreter.allocate_tensors()
    in_shape = list(interpreter.get_input_details()[0]["shape"])
    out_shape = list(interpreter.get_output_details()[0]["shape"])
    if in_shape not in ([1, FEATURE_DIM], [FEATURE_DIM]):
        print(f"Unexpected TFLite input shape {in_shape}", file=sys.stderr)
        return 1
    if out_shape not in ([1, 1], [1]):
        print(f"Unexpected TFLite output shape {out_shape}", file=sys.stderr)
        return 1

    keras_val = model.predict(x_val, verbose=0).reshape(-1)
    keras_test = model.predict(x_test, verbose=0).reshape(-1)
    tflite_val = tflite_predict(model_bytes, x_val)
    tflite_test = tflite_predict(model_bytes, x_test)
    max_diff = max(
        float(np.max(np.abs(keras_val - tflite_val))),
        float(np.max(np.abs(keras_test - tflite_test))),
    )
    if max_diff > 1e-4:
        print(f"Keras/TFLite max abs diff {max_diff} > 1e-4", file=sys.stderr)
        return 1

    threshold = choose_threshold(y_val.reshape(-1), tflite_val)

    def split_metrics(x_split: np.ndarray, y_split: np.ndarray, probs: np.ndarray) -> dict:
        y_flat = y_split.reshape(-1)
        ma = moving_average_probability(x_split)
        return {
            "tflite_at_threshold": metrics_at_threshold(y_split, probs, threshold),
            "tflite_at_0.5": metrics_at_threshold(y_split, probs, 0.5),
            "moving_average_at_0.5": metrics_at_threshold(y_split, ma, 0.5),
        }

    metrics_val = split_metrics(x_val, y_val, tflite_val)
    metrics_test = split_metrics(x_test, y_test, tflite_test)

    metadata_out = {
        "featureSchemaVersion": EXPECTED_SCHEMA_VERSION,
        "featureDimension": FEATURE_DIM,
        "minHistoryDays": MIN_HISTORY_DAYS,
        "decisionThreshold": threshold,
        "thresholdSelection": (
            "max validation balanced accuracy, grid 0.05..0.95 step 0.01, tie -> closest to 0.5"
        ),
        "trainingTimelineIds": timeline_ids,
        "splitDates": split["dates"],
        "tensorflowVersion": tf.__version__,
        "stub": False,
    }

    report = {
        "args": {k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
        "rows": {
            "train": len(x_train),
            "validation": len(x_val),
            "test": len(x_test),
        },
        "dates": split["dates"],
        "baseRate": {
            "train": float(y_train.mean()),
            "validation": float(y_val.mean()),
            "test": float(y_test.mean()),
        },
        "epochsRun": epochs_run,
        "bestEpoch": best_epoch,
        "decisionThreshold": threshold,
        "kerasTfliteMaxAbsDiff": max_diff,
        "metrics": {"validation": metrics_val, "test": metrics_test},
    }

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(model_bytes)
    args.metadata_output.parent.mkdir(parents=True, exist_ok=True)
    args.metadata_output.write_text(json.dumps(metadata_out, indent=2) + "\n", encoding="utf-8")
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"decisionThreshold={threshold:.4f}")
    for name, block in metrics_test.items():
        m = block
        auc = m["auc"]
        auc_s = f"{auc:.4f}" if auc is not None else "n/a"
        print(
            f"test {name}: balAcc={m['balancedAccuracy']:.4f} auc={auc_s} "
            f"brier={m['brier']:.4f} pComplete={m['predictedCompleteShare']:.4f}"
        )
    print(f"Wrote {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
