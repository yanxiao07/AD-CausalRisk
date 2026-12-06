"""Single-cohort, no-fit validation of saved 24-month probabilities.

The historical metrics remain available under ``metrics`` for the Java report
contract. Extended, research-only descriptions live under
``metrics.extensions`` so older report readers can ignore them. No function in
this module fits a model, estimates censoring, selects a threshold, or emits
participant identifiers.
"""

from collections import Counter
import json
import math
import random
import sys

from .performance_monitor import _bin, _summary

MAX_CASES = 2000
MIN_CELL = 5
BOOTSTRAP_SAMPLES = 1000
BOOTSTRAP_SEED = 20261203
DCA_THRESHOLDS = (0.05, 0.10, 0.15, 0.20, 0.25, 0.30, 0.40, 0.50)
OPTIONAL_FIELDS = {"ageYears", "sex", "mmse"}


def _number(value, lower, upper):
    return (type(value) in (int, float) and math.isfinite(value)
            and lower <= value <= upper)


def _normalise_sex(value):
    if value is None:
        return None
    if type(value) is not str or not value.strip() or len(value.strip()) > 20:
        raise ValueError("INVALID_VALIDATION_ROW")
    text = value.strip().upper()
    if text in ("M", "MALE"):
        return "MALE"
    if text in ("F", "FEMALE"):
        return "FEMALE"
    if text in ("OTHER", "NONBINARY", "NON_BINARY"):
        return "OTHER"
    return "UNKNOWN"


def _read_rows(rows):
    if type(rows) is not list or len(rows) > MAX_CASES:
        raise ValueError("INVALID_VALIDATION_BATCH")
    labels, probabilities, covariates = [], [], []
    counts = Counter()
    for row in rows:
        if type(row) is not dict:
            raise ValueError("INVALID_VALIDATION_ROW")
        keys = set(row)
        if not {"outcome", "probability"} <= keys or keys - OPTIONAL_FIELDS - {"outcome", "probability"}:
            raise ValueError("INVALID_VALIDATION_ROW")
        outcome, score = row["outcome"], row["probability"]
        if (outcome not in ("AD", "OTHER_DEMENTIA", "NO_EVENT", "UNKNOWN")
                or type(score) not in (float, int) or not math.isfinite(score) or not 0 <= score <= 1):
            raise ValueError("INVALID_VALIDATION_ROW")
        age = row.get("ageYears")
        mmse = row.get("mmse")
        if age is not None and not _number(age, 0, 120):
            raise ValueError("INVALID_VALIDATION_ROW")
        if mmse is not None and not _number(mmse, 0, 30):
            raise ValueError("INVALID_VALIDATION_ROW")
        label = None if outcome == "UNKNOWN" else int(outcome == "AD")
        labels.append(label)
        probabilities.append(score)
        covariates.append(dict(ageYears=None if age is None else float(age),
                               sex=_normalise_sex(row.get("sex")),
                               mmse=None if mmse is None else float(mmse)))
        counts[label, _bin(score)] += 1
    if not rows or any(count < MIN_CELL for count in counts.values()):
        return None
    return labels, probabilities, covariates


def _auc(labels, probabilities):
    positive = [p for y, p in zip(labels, probabilities) if y == 1]
    negative = [p for y, p in zip(labels, probabilities) if y == 0]
    if not positive or not negative:
        return None
    return sum((a > b) + 0.5 * (a == b) for a in positive for b in negative) / (
        len(positive) * len(negative))


def _known_metrics(labels, probabilities):
    known = [(y, p) for y, p in zip(labels, probabilities) if y is not None]
    if not known:
        return {"knownCases": 0, "brier": None, "auc": None,
                "meanPrediction": None}
    ys, ps = [y for y, _ in known], [p for _, p in known]
    return {"knownCases": len(known),
            "brier": math.fsum((p - y) ** 2 for y, p in known) / len(known),
            "auc": _auc(ys, ps),
            "meanPrediction": math.fsum(ps) / len(ps)}


def _percentile(values, fraction):
    if not values:
        return None
    ordered = sorted(values)
    position = (len(ordered) - 1) * fraction
    lower = math.floor(position)
    upper = math.ceil(position)
    if lower == upper:
        return ordered[lower]
    weight = position - lower
    return ordered[lower] * (1 - weight) + ordered[upper] * weight


def _bootstrap(labels, probabilities):
    known = [(y, p) for y, p in zip(labels, probabilities) if y is not None]
    if len(known) < MIN_CELL:
        return {"status": "SUPPRESSED", "reason": "SMALL_KNOWN_SAMPLE",
                "samples": 0, "seed": BOOTSTRAP_SEED, "brier": None, "auc": None}
    rng = random.Random(BOOTSTRAP_SEED)
    briers, aucs, skipped = [], [], 0
    for _ in range(BOOTSTRAP_SAMPLES):
        sample = [known[rng.randrange(len(known))] for _ in range(len(known))]
        ys = [y for y, _ in sample]
        ps = [p for _, p in sample]
        briers.append(math.fsum((p - y) ** 2 for y, p in sample) / len(sample))
        auc = _auc(ys, ps)
        if auc is None:
            skipped += 1
        else:
            aucs.append(auc)
    return {
        "status": "COMPLETED" if aucs else "PARTIAL",
        "reason": None if aucs else "SINGLE_KNOWN_CLASS",
        "samples": BOOTSTRAP_SAMPLES,
        "seed": BOOTSTRAP_SEED,
        "method": "PERCENTILE",
        "brier": {"lower": _percentile(briers, 0.025),
                  "upper": _percentile(briers, 0.975)},
        "auc": None if not aucs else {
            "lower": _percentile(aucs, 0.025),
            "upper": _percentile(aucs, 0.975),
            "validSamples": len(aucs),
            "skippedSamples": skipped,
        },
    }


def _subgroup_value(name, covariate, row):
    value = row.get(covariate)
    if value is None:
        return "UNKNOWN"
    if covariate == "ageYears":
        return "<65" if value < 65 else "65-74" if value < 75 else "75+"
    if covariate == "mmse":
        return "<24" if value < 24 else "24-29" if value < 30 else "30"
    return value


def _subgroup_metrics(labels, probabilities):
    n = len(labels)
    known = [y for y in labels if y is not None]
    ad = known.count(1)
    non_ad = known.count(0)
    if n < MIN_CELL or ad < MIN_CELL or non_ad < MIN_CELL:
        return {"suppressed": True, "message": "样本量不足",
                "n": None, "knownCases": None, "brier": None, "auc": None}
    values = _known_metrics(labels, probabilities)
    return {"suppressed": False, "message": None, "n": n,
            "knownCases": values["knownCases"], "brier": values["brier"],
            "auc": values["auc"], "meanPrediction": values["meanPrediction"]}


def _subgroups(labels, probabilities, covariates):
    result = {}
    for covariate, name in (("ageYears", "age"),
                            ("sex", "sex"), ("mmse", "mmse")):
        groups = {}
        buckets = {}
        for index, row in enumerate(covariates):
            key = _subgroup_value(name, covariate, row)
            buckets.setdefault(key, []).append(index)
        for key, indexes in sorted(buckets.items()):
            groups[key] = _subgroup_metrics(
                [labels[i] for i in indexes],
                [probabilities[i] for i in indexes])
        result[name] = groups
    return result


def _dca(labels, probabilities):
    points, treat_all = [], []
    n = len(labels)
    selected_counts = [sum(p >= threshold for p in probabilities) for threshold in DCA_THRESHOLDS]
    # Suppress the whole curve if any threshold would expose a 1-4 person cell, or if two
    # adjacent thresholds differ by only 1-4 people. The latter is a difference attack even when
    # both published selected counts are >=5.
    adjacent_small_difference = any(
        0 < abs(left - right) < MIN_CELL
        for left, right in zip(selected_counts, selected_counts[1:]))
    selected_outcome_counts = []
    for threshold in DCA_THRESHOLDS:
        selected = [p >= threshold for p in probabilities]
        selected_outcome_counts.append((
            sum(d and y == 1 for d, y in zip(selected, labels)),
            sum(d and y == 0 for d, y in zip(selected, labels)),
            sum(d and y is None for d, y in zip(selected, labels)),
        ))
    outcome_cell_small = any(
        0 < count < MIN_CELL
        for counts in selected_outcome_counts
        for count in counts)
    adjacent_outcome_difference = any(
        any(0 < abs(left[index] - right[index]) < MIN_CELL for index in range(3))
        for left, right in zip(selected_outcome_counts, selected_outcome_counts[1:]))
    jointly_suppressed = (n < MIN_CELL
                          or any(0 < count < MIN_CELL for count in selected_counts)
                          or adjacent_small_difference
                          or outcome_cell_small
                          or adjacent_outcome_difference)
    for threshold, count in zip(DCA_THRESHOLDS, selected_counts):
        selected = [p >= threshold for p in probabilities]
        odds = threshold / (1 - threshold)
        tp = sum(d and y == 1 for d, y in zip(selected, labels))
        fp = sum(d and y == 0 for d, y in zip(selected, labels))
        unknown_selected = [i for i, (d, y) in enumerate(zip(selected, labels))
                            if d and y is None]
        base = (tp - fp * odds) / n
        low = base + math.fsum(min(-odds, 1.0) for _ in unknown_selected) / n
        high = base + math.fsum(max(-odds, 1.0) for _ in unknown_selected) / n
        suppressed = jointly_suppressed
        message = None
        if suppressed:
            message = "样本量不足" if n < MIN_CELL else "跨阈值小组样本量不足"
        points.append({
            "threshold": threshold,
            "selected": None if suppressed else count,
            "suppressed": suppressed,
            "message": message,
            "netBenefit": None if suppressed else {"lower": low, "upper": high},
        })
        treat_all_base = (sum(1 for y in labels if y == 1) - sum(1 for y in labels if y == 0) * odds) / n
        unknown_all = [y for y in labels if y is None]
        all_low = treat_all_base + math.fsum(min(-odds, 1.0) for _ in unknown_all) / n
        all_high = treat_all_base + math.fsum(max(-odds, 1.0) for _ in unknown_all) / n
        treat_all.append({
            "threshold": threshold,
            "suppressed": suppressed,
            "netBenefit": None if suppressed else {"lower": all_low, "upper": all_high},
        })
    return {
        "status": "COMPLETED",
        "thresholds": list(DCA_THRESHOLDS),
        "model": points,
        "treatAll": treat_all,
        "selectNone": {"netBenefit": {"lower": 0.0, "upper": 0.0}},
        "suppressionRule": "SUPPRESS_ANY_SELECTED_CELL_BELOW_FIVE_OR_ADJACENT_DIFFERENCE_BELOW_FIVE_OR_OUTCOME_CELL_BELOW_FIVE_OR_ADJACENT_OUTCOME_DIFFERENCE_BELOW_FIVE",
        "jointlySuppressed": jointly_suppressed,
        "clinicalUtilityEstablished": False,
        "clinicalThresholdRecommendation": None,
    }


def _missing_outcome_sensitivity(labels, probabilities):
    scenarios = {}
    for key, fill in (("knownOnly", None),
                      ("unknownAsEvent", 1),
                      ("unknownAsNonEvent", 0)):
        subset = [(y, p) for y, p in zip(labels, probabilities)
                  if y is not None or fill is not None]
        if not subset:
            scenarios[key] = {"status": "SUPPRESSED", "reason": "EMPTY_SAMPLE"}
            continue
        ys = [fill if y is None else y for y, _ in subset]
        ps = [p for _, p in subset]
        ad, non_ad = ys.count(1), ys.count(0)
        if len(subset) < MIN_CELL or ad < MIN_CELL or non_ad < MIN_CELL:
            scenarios[key] = {"status": "SUPPRESSED", "reason": "SMALL_OUTCOME_CLASS",
                              "cases": len(subset), "metrics": None}
            continue
        scenarios[key] = {
            "status": "COMPLETED", "reason": None, "cases": len(subset),
            "metrics": {
                "brier": math.fsum((p - y) ** 2 for y, p in zip(ys, ps)) / len(ys),
                "auc": _auc(ys, ps),
                "observedRate": ad / len(ys),
            },
        }
    return {
        "status": "COMPLETED",
        "scenarios": scenarios,
        "unknownCases": labels.count(None),
        "meaning": "ATTAINABLE_SCENARIOS_NOT_CAUSAL_OR_MISSING_AT_RANDOM_CLAIM",
    }


def _calibration_bins(bins):
    result = []
    for item in bins:
        if item["subjects"] < MIN_CELL:
            result.append({"lower": item["lower"], "upper": item["upper"],
                           "suppressed": True, "message": "样本量不足"})
        else:
            result.append({
                "lower": item["lower"], "upper": item["upper"],
                "suppressed": False, "message": None,
                "subjects": item["subjects"],
                "knownAD": item["knownAD"], "knownNonAD": item["knownNonAD"],
                "unknown": item["unknown"],
                "meanPrediction": item["meanPrediction"],
                "observedADRateBounds": item["fullGroupADRateBounds"],
                "signedGapBounds": item["signedGapBounds"],
            })
    return result


def evaluate(rows):
    parsed = _read_rows(rows)
    if parsed is None:
        return {"status": "SUPPRESSED", "reason": "SMALL_OUTCOME_RISK_CELL", "metrics": None}
    labels, probabilities, covariates = parsed
    summary = _summary(labels, probabilities)
    auc = None
    if summary["knownOutcomeClassStatus"] == "TWO_KNOWN_CLASSES":
        auc = _auc(labels, probabilities)
    metrics = {
        "knownSubsetBrier": summary["knownSubsetBrier"],
        "knownSubsetAuc": auc,
        "meanPrediction": summary["meanPrediction"],
        "brierBounds": summary["brierBounds"],
        "observedRateBounds": summary["fullGroupADRateBounds"],
        "eceBounds": summary["eceBounds"],
        "knownCases": summary["knownAD"] + summary["knownNonAD"],
        "unknownCases": summary["unknown"],
        "extensions": {
            "schemaVersion": "cohort-validation-extensions-v1",
            "calibrationBins": _calibration_bins(summary["calibrationBins"]),
            "bootstrap": _bootstrap(labels, probabilities),
            "subgroups": _subgroups(labels, probabilities, covariates),
            "decisionCurve": _dca(labels, probabilities),
            "missingOutcomeSensitivity": _missing_outcome_sensitivity(
                labels, probabilities),
            "researchUseOnly": True,
            "notice": "研究验证用途，非临床诊断。",
        },
    }
    return {"status": "COMPLETED", "reason": None, "metrics": metrics}


def main():
    raw = sys.stdin.buffer.read(1048577)
    if len(raw) > 1048576:
        raise ValueError("VALIDATION_INPUT_TOO_LARGE")
    result = evaluate(json.loads(raw))
    print(json.dumps(result, allow_nan=False, separators=(",", ":")))


if __name__ == "__main__":
    main()
