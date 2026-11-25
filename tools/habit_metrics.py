from __future__ import annotations

import numpy as np

WINDOW_DAYS = 7
FEATURES_PER_DAY = 6
HISTORY_DIM = WINDOW_DAYS * FEATURES_PER_DAY


def _flat1d(a: np.ndarray) -> np.ndarray:
    return np.asarray(a, dtype=np.float64).reshape(-1)


def rank_auc(labels: np.ndarray, scores: np.ndarray) -> float | None:
    labels = _flat1d(labels).astype(bool)
    scores = _flat1d(scores)
    if labels.size < 2:
        return None
    positive_count = int(labels.sum())
    negative_count = labels.size - positive_count
    if positive_count == 0 or negative_count == 0:
        return None

    order = np.argsort(scores, kind="stable")
    sorted_scores = scores[order]
    ranks = np.empty(scores.size, dtype=np.float64)
    position = 0
    while position < sorted_scores.size:
        end = position
        while end + 1 < sorted_scores.size and sorted_scores[end + 1] == sorted_scores[position]:
            end += 1
        average_rank = (position + end + 2) / 2.0
        for i in range(position, end + 1):
            ranks[order[i]] = average_rank
        position = end + 1

    positive_rank_sum = ranks[labels].sum()
    positives = float(positive_count)
    auc = (positive_rank_sum - positives * (positives + 1.0) / 2.0) / (positives * negative_count)
    return float(np.clip(auc, 0.0, 1.0))


def prediction_metrics(
    labels: np.ndarray,
    probabilities: np.ndarray,
    predicted: np.ndarray,
) -> dict:
    labels = _flat1d(labels).astype(bool)
    probabilities = np.clip(_flat1d(probabilities), 0.0, 1.0)
    predicted = _flat1d(predicted).astype(bool)
    if labels.size == 0:
        raise ValueError("empty input")

    positive_count = int(labels.sum())
    base_rate = positive_count / labels.size

    true_positive = int(np.sum(predicted & labels))
    false_negative = int(np.sum(~predicted & labels))
    true_negative = int(np.sum(~predicted & ~labels))
    false_positive = int(np.sum(predicted & ~labels))

    recall_positive = 0.0 if positive_count == 0 else true_positive / positive_count
    negative_count = labels.size - positive_count
    recall_negative = 0.0 if negative_count == 0 else true_negative / negative_count
    balanced_accuracy = (recall_positive + recall_negative) / 2.0

    accuracy = (true_positive + true_negative) / labels.size
    brier = float(np.mean((probabilities - labels.astype(np.float64)) ** 2))
    predicted_complete_share = float(np.mean(predicted))

    return {
        "sampleCount": int(labels.size),
        "baseRate": float(base_rate),
        "accuracy": float(accuracy),
        "balancedAccuracy": float(balanced_accuracy),
        "auc": rank_auc(labels, probabilities),
        "brier": brier,
        "predictedCompleteShare": predicted_complete_share,
    }


def choose_threshold(labels: np.ndarray, probabilities: np.ndarray) -> float:
    labels = _flat1d(labels).astype(bool)
    probabilities = np.clip(_flat1d(probabilities), 0.0, 1.0)
    grid = np.round(np.arange(0.05, 0.951, 0.01), 2)
    best_t = 0.5
    best_bal = -1.0
    for t in grid:
        predicted = probabilities >= t
        metrics = prediction_metrics(labels, probabilities, predicted)
        bal = metrics["balancedAccuracy"]
        if bal > best_bal + 1e-12:
            best_bal = bal
            best_t = float(t)
        elif abs(bal - best_bal) <= 1e-12:
            if abs(float(t) - 0.5) < abs(best_t - 0.5):
                best_t = float(t)
            elif abs(abs(float(t) - 0.5) - abs(best_t - 0.5)) <= 1e-12 and float(t) < best_t:
                best_t = float(t)
    return best_t


def moving_average_probability(x: np.ndarray) -> np.ndarray:
    x = np.asarray(x, dtype=np.float32)
    h = x[:, :HISTORY_DIM]
    completed = h[:, 0::6]
    inactive = h[:, 1::6]
    active_mask = inactive < 0.5
    weights = active_mask.astype(np.float32)
    weighted_sum = (completed * weights).sum(axis=1)
    counts = weights.sum(axis=1)
    out = np.full(x.shape[0], 0.5, dtype=np.float32)
    np.divide(weighted_sum, counts, out=out, where=counts > 0)
    return out


def time_based_split(
    dates: np.ndarray,
    val_fraction: float,
    test_fraction: float,
) -> dict:
    unique_dates = sorted(set(np.asarray(dates).reshape(-1).astype(str).tolist()))
    n = len(unique_dates)
    if n < 10:
        raise ValueError("need at least 10 unique dates")
    if val_fraction <= 0 or test_fraction <= 0 or val_fraction + test_fraction >= 1:
        raise ValueError("invalid split fractions")

    n_test = max(1, round(n * test_fraction))
    n_val = max(1, round(n * val_fraction))
    n_train = n - n_val - n_test
    if n_train < 1:
        raise ValueError("split leaves no training dates")

    train_dates = unique_dates[:n_train]
    val_dates = unique_dates[n_train : n_train + n_val]
    test_dates = unique_dates[n_train + n_val :]

    dates_flat = np.asarray(dates).reshape(-1).astype(str)

    def mask_for(date_list: list[str]) -> np.ndarray:
        s = set(date_list)
        return np.array([d in s for d in dates_flat], dtype=bool)

    return {
        "train": mask_for(train_dates),
        "validation": mask_for(val_dates),
        "test": mask_for(test_dates),
        "dates": {
            "train": [train_dates[0], train_dates[-1], len(train_dates)],
            "validation": [val_dates[0], val_dates[-1], len(val_dates)],
            "test": [test_dates[0], test_dates[-1], len(test_dates)],
        },
    }
