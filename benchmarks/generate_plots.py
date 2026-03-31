#!/usr/bin/env python3
"""Generate benchmark plots for HW3 report from results.csv."""

import csv
import os
import matplotlib.pyplot as plt
import matplotlib
import numpy as np

matplotlib.rcParams['figure.dpi'] = 150
matplotlib.rcParams['savefig.dpi'] = 150
matplotlib.rcParams['font.size'] = 11

RESULTS_CSV = os.path.join(os.path.dirname(__file__), 'results.csv')
PLOTS_DIR = os.path.join(os.path.dirname(__file__), 'plots')
os.makedirs(PLOTS_DIR, exist_ok=True)

def load_csv():
    rows = []
    with open(RESULTS_CSV, 'r') as f:
        reader = csv.DictReader(f)
        for row in reader:
            rows.append(row)
    return rows

def get_all_rows(rows):
    """Filter to only ALL operation type rows."""
    return [r for r in rows if r['operationType'] == 'ALL']

def find_row(rows, **kwargs):
    """Find a row matching all kwargs."""
    for r in rows:
        match = True
        for k, v in kwargs.items():
            if str(r[k]) != str(v):
                match = False
                break
        if match:
            return r
    return None

def plot_part_a_throughput(all_rows):
    """Graph 1: Throughput comparison by topology (Part A)."""
    topologies = ['mesh', 'ring', 'star']
    put_ratios = [0.8, 0.2]
    labels = ['Write-heavy (80% PUT)', 'Read-heavy (20% PUT)']
    colors = ['#2196F3', '#4CAF50']

    x = np.arange(len(topologies))
    width = 0.35

    fig, ax = plt.subplots(figsize=(8, 5))

    for i, (pr, label, color) in enumerate(zip(put_ratios, labels, colors)):
        vals = []
        for topo in topologies:
            row = find_row(all_rows, mode='multi', topology=topo,
                           putRatio=f'{pr:.3f}', threads='16', keySpace='10000',
                           operationType='ALL')
            vals.append(float(row['throughputOpsSec']))
        bars = ax.bar(x + i * width, vals, width, label=label, color=color, edgecolor='white')
        for bar, val in zip(bars, vals):
            ax.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 30,
                    f'{val:.0f}', ha='center', va='bottom', fontsize=9)

    ax.set_xlabel('Topology')
    ax.set_ylabel('Throughput (ops/sec)')
    ax.set_title('Part A: Throughput by Topology')
    ax.set_xticks(x + width / 2)
    ax.set_xticklabels([t.capitalize() for t in topologies])
    ax.legend()
    ax.set_ylim(0, ax.get_ylim()[1] * 1.12)
    ax.grid(axis='y', alpha=0.3)
    fig.tight_layout()
    fig.savefig(os.path.join(PLOTS_DIR, 'part_a_throughput.png'))
    plt.close(fig)
    print('Saved part_a_throughput.png')

def plot_part_a_latency(all_rows):
    """Graph 2: Latency percentiles by topology (Part A, write-heavy)."""
    topologies = ['mesh', 'ring', 'star']
    percentiles = ['p50Ms', 'p75Ms', 'p95Ms', 'p99Ms']
    pct_labels = ['p50', 'p75', 'p95', 'p99']
    colors = ['#66BB6A', '#42A5F5', '#FFA726', '#EF5350']

    x = np.arange(len(topologies))
    n = len(percentiles)
    width = 0.18

    fig, ax = plt.subplots(figsize=(9, 5))

    for i, (pct, label, color) in enumerate(zip(percentiles, pct_labels, colors)):
        vals = []
        for topo in topologies:
            row = find_row(all_rows, mode='multi', topology=topo,
                           putRatio='0.800', threads='16', keySpace='10000',
                           operationType='ALL')
            vals.append(float(row[pct]))
        bars = ax.bar(x + i * width - (n - 1) * width / 2, vals, width,
                      label=label, color=color, edgecolor='white')
        for bar, val in zip(bars, vals):
            ax.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 0.2,
                    f'{val:.1f}', ha='center', va='bottom', fontsize=8)

    ax.set_xlabel('Topology')
    ax.set_ylabel('Latency (ms)')
    ax.set_title('Part A: Latency Percentiles by Topology (Write-heavy, 80% PUT)')
    ax.set_xticks(x)
    ax.set_xticklabels([t.capitalize() for t in topologies])
    ax.legend()
    ax.set_ylim(0, ax.get_ylim()[1] * 1.15)
    ax.grid(axis='y', alpha=0.3)
    fig.tight_layout()
    fig.savefig(os.path.join(PLOTS_DIR, 'part_a_latency.png'))
    plt.close(fig)
    print('Saved part_a_latency.png')

def plot_part_b_conflict(all_rows):
    """Graph 3: Conflict impact — keySpace comparison (Part B)."""
    key_spaces = ['5', '10000']
    ks_labels = ['keySpace=5\n(high conflict)', 'keySpace=10000\n(low conflict)']

    metrics = ['throughputOpsSec', 'avgMs', 'p50Ms', 'p95Ms', 'p99Ms']
    metric_labels = ['Throughput\n(ops/sec)', 'Avg (ms)', 'p50 (ms)', 'p95 (ms)', 'p99 (ms)']

    fig, axes = plt.subplots(1, 2, figsize=(12, 5))

    # Left: throughput
    vals = []
    for ks in key_spaces:
        row = find_row(all_rows, mode='multi', topology='mesh',
                       putRatio='1.000', threads='32', keySpace=ks,
                       operationType='ALL')
        vals.append(float(row['throughputOpsSec']))
    colors_tp = ['#EF5350', '#42A5F5']
    bars = axes[0].bar(ks_labels, vals, color=colors_tp, edgecolor='white', width=0.5)
    for bar, val in zip(bars, vals):
        axes[0].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 30,
                     f'{val:.0f}', ha='center', va='bottom', fontsize=10)
    axes[0].set_ylabel('Throughput (ops/sec)')
    axes[0].set_title('Throughput by Key Space')
    axes[0].set_ylim(0, max(vals) * 1.15)
    axes[0].grid(axis='y', alpha=0.3)

    # Right: latency percentiles
    pcts = ['avgMs', 'p50Ms', 'p95Ms', 'p99Ms']
    pct_labels = ['avg', 'p50', 'p95', 'p99']
    x = np.arange(len(pcts))
    width = 0.35
    colors_ks = ['#EF5350', '#42A5F5']

    for i, (ks, ks_lbl, color) in enumerate(zip(key_spaces, ['keySpace=5', 'keySpace=10000'], colors_ks)):
        row = find_row(all_rows, mode='multi', topology='mesh',
                       putRatio='1.000', threads='32', keySpace=ks,
                       operationType='ALL')
        vals = [float(row[p]) for p in pcts]
        bars = axes[1].bar(x + i * width, vals, width, label=ks_lbl, color=color, edgecolor='white')
        for bar, val in zip(bars, vals):
            axes[1].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 0.3,
                         f'{val:.1f}', ha='center', va='bottom', fontsize=8)

    axes[1].set_xlabel('Percentile')
    axes[1].set_ylabel('Latency (ms)')
    axes[1].set_title('Latency by Key Space')
    axes[1].set_xticks(x + width / 2)
    axes[1].set_xticklabels(pct_labels)
    axes[1].legend()
    axes[1].set_ylim(0, axes[1].get_ylim()[1] * 1.15)
    axes[1].grid(axis='y', alpha=0.3)

    fig.suptitle('Part B: Conflict Impact (mesh, 32 threads, 100% PUT)', fontsize=13, y=1.02)
    fig.tight_layout()
    fig.savefig(os.path.join(PLOTS_DIR, 'part_b_conflict.png'), bbox_inches='tight')
    plt.close(fig)
    print('Saved part_b_conflict.png')

def plot_part_c_comparison(rows):
    """Graph 4: Single-leader vs Multi-leader comparison (Part C)."""
    all_rows = [r for r in rows if r['operationType'] == 'ALL']

    # single async rf=1
    single_async = find_row(all_rows, mode='single', replicationMode='async', rf='1',
                            threads='16', keySpace='10000')
    # single sync rf=3
    single_sync = find_row(all_rows, mode='single', replicationMode='sync', rf='3',
                           threads='16', keySpace='10000')
    # multi mesh (reuse Part A data with putRatio=0.8)
    multi_mesh = find_row(all_rows, mode='multi', topology='mesh',
                          putRatio='0.800', threads='16', keySpace='10000')
    # multi star (reuse Part A data with putRatio=0.8)
    multi_star = find_row(all_rows, mode='multi', topology='star',
                          putRatio='0.800', threads='16', keySpace='10000')

    configs = [single_async, single_sync, multi_mesh, multi_star]
    labels = ['Single\nasync RF=1', 'Single\nsync RF=3', 'Multi\nmesh', 'Multi\nstar']
    colors = ['#78909C', '#546E7A', '#2196F3', '#1565C0']

    fig, axes = plt.subplots(1, 2, figsize=(13, 5))

    # Left: throughput
    tp_vals = [float(c['throughputOpsSec']) for c in configs]
    bars = axes[0].bar(labels, tp_vals, color=colors, edgecolor='white', width=0.6)
    for bar, val in zip(bars, tp_vals):
        axes[0].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 30,
                     f'{val:.0f}', ha='center', va='bottom', fontsize=10)
    axes[0].set_ylabel('Throughput (ops/sec)')
    axes[0].set_title('Throughput Comparison')
    axes[0].set_ylim(0, max(tp_vals) * 1.15)
    axes[0].grid(axis='y', alpha=0.3)

    # Right: latency
    pcts = ['avgMs', 'p50Ms', 'p95Ms', 'p99Ms']
    pct_labels = ['avg', 'p50', 'p95', 'p99']
    x = np.arange(len(pcts))
    width = 0.2

    for i, (cfg, label, color) in enumerate(zip(configs, labels, colors)):
        vals = [float(cfg[p]) for p in pcts]
        short_label = label.replace('\n', ' ')
        bars = axes[1].bar(x + i * width - 1.5 * width, vals, width,
                           label=short_label, color=color, edgecolor='white')

    axes[1].set_xlabel('Percentile')
    axes[1].set_ylabel('Latency (ms)')
    axes[1].set_title('Latency Comparison')
    axes[1].set_xticks(x)
    axes[1].set_xticklabels(pct_labels)
    axes[1].legend(fontsize=8, loc='upper left')
    axes[1].set_ylim(0, axes[1].get_ylim()[1] * 1.15)
    axes[1].grid(axis='y', alpha=0.3)

    fig.suptitle('Part C: Single-leader vs Multi-leader (16 threads, 80% PUT)', fontsize=13, y=1.02)
    fig.tight_layout()
    fig.savefig(os.path.join(PLOTS_DIR, 'part_c_comparison.png'), bbox_inches='tight')
    plt.close(fig)
    print('Saved part_c_comparison.png')

def main():
    rows = load_csv()
    all_rows = get_all_rows(rows)
    print(f'Loaded {len(rows)} rows ({len(all_rows)} ALL rows)')

    plot_part_a_throughput(all_rows)
    plot_part_a_latency(all_rows)
    plot_part_b_conflict(all_rows)
    plot_part_c_comparison(rows)
    print('All plots generated.')

if __name__ == '__main__':
    main()
