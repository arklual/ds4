import csv
import math
from collections import defaultdict
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt


ROOT = Path(__file__).resolve().parent
CSV_PATH = ROOT / "results.csv"
PLOTS_DIR = ROOT / "plots"

COLOR = {
    "async": "#3B82F6",
    "sync": "#EF4444",
    "semi-sync": "#10B981",
}


def to_ratio_key(raw: str) -> str:
    return f"{float(raw):.3f}"


def load_all_rows():
    if not CSV_PATH.exists():
        raise FileNotFoundError(f"Missing benchmarks file: {CSV_PATH}")

    rows = []
    with CSV_PATH.open("r", encoding="utf-8", newline="") as file:
        reader = csv.DictReader(file)
        for row in reader:
            if row.get("operationType") != "ALL":
                continue
            rows.append(
                {
                    "mode": row["replicationMode"],
                    "rf": int(row["rf"]),
                    "putRatio": to_ratio_key(row["putRatio"]),
                    "throughput": float(row["throughputOpsSec"]),
                    "p95": float(row["p95Ms"]),
                },
            )
    return rows


def build_index(rows):
    index = defaultdict(list)
    for row in rows:
        index[(row["mode"], row["rf"], row["putRatio"])].append(row)
    return index


def pick(index, mode: str, rf: int, put_ratio: str, use_last: bool):
    candidates = index.get((mode, rf, put_ratio), [])
    if not candidates:
        raise ValueError(f"Missing data for mode={mode}, rf={rf}, putRatio={put_ratio}")
    return candidates[-1] if use_last else candidates[0]


def style_axes(ax, title: str, y_label: str):
    ax.set_title(title, fontsize=15, fontweight="bold", pad=12)
    ax.set_xlabel("Replication Factor (RF)", fontsize=12)
    ax.set_ylabel(y_label, fontsize=12)
    ax.grid(True, alpha=0.3)
    ax.set_xticks([1, 2, 3])
    for spine in ["top", "right"]:
        ax.spines[spine].set_visible(False)


def annotate_points(ax, xs, ys, precision=1):
    y_min = min(ys)
    y_max = max(ys)
    offset = (y_max - y_min) * 0.05
    if math.isclose(offset, 0.0):
        offset = 0.1
    for x, y in zip(xs, ys):
        ax.text(
            x,
            y + offset,
            f"{y:.{precision}f}",
            ha="center",
            va="bottom",
            fontsize=10,
            fontweight="semibold",
        )


def save_plot(fig, filename: str):
    PLOTS_DIR.mkdir(parents=True, exist_ok=True)
    output = PLOTS_DIR / filename
    fig.tight_layout()
    fig.savefig(output, dpi=220, bbox_inches="tight")
    plt.close(fig)
    print(f"Saved: {output}")


def plot_throughput_vs_rf(index, put_ratio: str, title: str, filename: str):
    rf_values = [1, 2, 3]
    async_values = [pick(index, "async", rf, put_ratio, use_last=False)["throughput"] for rf in rf_values]
    sync_values = [pick(index, "sync", rf, put_ratio, use_last=False)["throughput"] for rf in rf_values]

    fig, ax = plt.subplots(figsize=(10.5, 6.2))
    ax.plot(
        rf_values,
        async_values,
        marker="o",
        linewidth=2.8,
        markersize=8,
        color=COLOR["async"],
        label="async",
    )
    ax.plot(
        rf_values,
        sync_values,
        marker="o",
        linewidth=2.8,
        markersize=8,
        color=COLOR["sync"],
        label="sync",
    )

    style_axes(ax, title=title, y_label="Throughput (ops/sec)")
    annotate_points(ax, rf_values, async_values, precision=0)
    annotate_points(ax, rf_values, sync_values, precision=0)
    ax.legend(loc="best", frameon=True)
    save_plot(fig, filename)


def plot_p95_vs_rf(index, put_ratio: str, title: str, filename: str):
    rf_values = [1, 2, 3]
    async_values = [pick(index, "async", rf, put_ratio, use_last=False)["p95"] for rf in rf_values]
    sync_values = [pick(index, "sync", rf, put_ratio, use_last=False)["p95"] for rf in rf_values]

    fig, ax = plt.subplots(figsize=(10.5, 6.2))
    ax.plot(
        rf_values,
        async_values,
        marker="o",
        linewidth=2.8,
        markersize=8,
        color=COLOR["async"],
        label="async",
    )
    ax.plot(
        rf_values,
        sync_values,
        marker="o",
        linewidth=2.8,
        markersize=8,
        color=COLOR["sync"],
        label="sync",
    )

    style_axes(ax, title=title, y_label="p95 latency (ms)")
    annotate_points(ax, rf_values, async_values, precision=2)
    annotate_points(ax, rf_values, sync_values, precision=2)
    ax.legend(loc="best", frameon=True)
    save_plot(fig, filename)


def plot_rf3_mode_comparison(index):
    modes = ["async", "semi-sync", "sync"]
    labels = ["async", "semi-sync (K=1)", "sync"]
    x = range(len(modes))
    width = 0.36

    throughput_write = [pick(index, mode, 3, "0.800", use_last=True)["throughput"] for mode in modes]
    throughput_read = [pick(index, mode, 3, "0.200", use_last=True)["throughput"] for mode in modes]
    p95_write = [pick(index, mode, 3, "0.800", use_last=True)["p95"] for mode in modes]
    p95_read = [pick(index, mode, 3, "0.200", use_last=True)["p95"] for mode in modes]

    fig, axes = plt.subplots(1, 2, figsize=(15, 6.2))

    ax = axes[0]
    bars_w = ax.bar([i - width / 2 for i in x], throughput_write, width, label="write-heavy (0.8)", color="#2563EB")
    bars_r = ax.bar([i + width / 2 for i in x], throughput_read, width, label="read-heavy (0.2)", color="#0EA5E9")
    ax.set_title("RF=3: Throughput by mode", fontsize=14, fontweight="bold", pad=10)
    ax.set_ylabel("Throughput (ops/sec)")
    ax.set_xticks(list(x))
    ax.set_xticklabels(labels)
    ax.grid(True, axis="y", alpha=0.3)
    for bars in [bars_w, bars_r]:
        for bar in bars:
            h = bar.get_height()
            ax.text(bar.get_x() + bar.get_width() / 2, h + 30, f"{h:.0f}", ha="center", va="bottom", fontsize=9)
    ax.legend(frameon=True)
    ax.spines["top"].set_visible(False)
    ax.spines["right"].set_visible(False)

    ax = axes[1]
    bars_w = ax.bar([i - width / 2 for i in x], p95_write, width, label="write-heavy (0.8)", color="#F59E0B")
    bars_r = ax.bar([i + width / 2 for i in x], p95_read, width, label="read-heavy (0.2)", color="#F97316")
    ax.set_title("RF=3: p95 latency by mode", fontsize=14, fontweight="bold", pad=10)
    ax.set_ylabel("p95 latency (ms)")
    ax.set_xticks(list(x))
    ax.set_xticklabels(labels)
    ax.grid(True, axis="y", alpha=0.3)
    for bars in [bars_w, bars_r]:
        for bar in bars:
            h = bar.get_height()
            ax.text(bar.get_x() + bar.get_width() / 2, h + 0.04, f"{h:.2f}", ha="center", va="bottom", fontsize=9)
    ax.legend(frameon=True)
    ax.spines["top"].set_visible(False)
    ax.spines["right"].set_visible(False)

    fig.suptitle("Mode comparison at RF=3", fontsize=16, fontweight="bold", y=1.02)
    save_plot(fig, "rf3_mode_comparison.png")


def main():
    plt.style.use("seaborn-v0_8-whitegrid")

    rows = load_all_rows()
    if not rows:
        raise ValueError("No ALL-operation benchmark rows found in results.csv")

    index = build_index(rows)

    plot_throughput_vs_rf(
        index=index,
        put_ratio="0.800",
        title="Throughput vs RF (write-heavy, putRatio=0.8)",
        filename="throughput_vs_rf_write_heavy.png",
    )
    plot_throughput_vs_rf(
        index=index,
        put_ratio="0.200",
        title="Throughput vs RF (read-heavy, putRatio=0.2)",
        filename="throughput_vs_rf_read_heavy.png",
    )
    plot_p95_vs_rf(
        index=index,
        put_ratio="0.800",
        title="p95 latency vs RF (write-heavy, putRatio=0.8)",
        filename="p95_vs_rf_write_heavy.png",
    )
    plot_p95_vs_rf(
        index=index,
        put_ratio="0.200",
        title="p95 latency vs RF (read-heavy, putRatio=0.2)",
        filename="p95_vs_rf_read_heavy.png",
    )
    plot_rf3_mode_comparison(index=index)


if __name__ == "__main__":
    main()
