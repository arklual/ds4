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


def find_row(rows, **kwargs):
    for r in rows:
        if all(str(r.get(k)) == str(v) for k, v in kwargs.items()):
            return r
    return None


def find_rows(rows, **kwargs):
    return [r for r in rows if all(str(r.get(k)) == str(v) for k, v in kwargs.items())]


def plot_part_a_throughput(rows):
    configs = [('3', '3'), ('4', '2'), ('5', '1')]
    config_labels = ['W=3, R=3', 'W=4, R=2', 'W=5, R=1']

    all_rows = find_rows(rows, mode='leaderless', quorumMode='strict',
                         operationType='ALL', totalOps='300', keySpace='100')

    def get_throughput(w, r, ratio):
        row = find_row(all_rows, W=w, R=r, putRatio=ratio)
        return float(row['throughputOpsSec']) if row else 0.0

    write_heavy = [get_throughput(w, r, '0.800') for w, r in configs]
    read_heavy = [get_throughput(w, r, '0.200') for w, r in configs]

    x = np.arange(len(configs))
    width = 0.38

    fig, ax = plt.subplots(figsize=(9, 5.5))
    bars1 = ax.bar(x - width / 2, write_heavy, width,
                   label='Write-heavy (80% PUT)', color='#2563EB', edgecolor='white')
    bars2 = ax.bar(x + width / 2, read_heavy, width,
                   label='Read-heavy (20% PUT)', color='#10B981', edgecolor='white')

    for bars in (bars1, bars2):
        for bar in bars:
            h = bar.get_height()
            ax.text(bar.get_x() + bar.get_width() / 2, h + 15,
                    f'{h:.0f}', ha='center', va='bottom', fontsize=9)

    ax.set_xlabel('Quorum Configuration')
    ax.set_ylabel('Throughput (ops/sec)')
    ax.set_title('Part A: Throughput by Quorum Config (strict, 7 nodes, single-threaded)')
    ax.set_xticks(x)
    ax.set_xticklabels(config_labels)
    ax.legend(loc='lower right')
    ax.set_ylim(0, max(write_heavy + read_heavy) * 1.18)
    ax.grid(axis='y', alpha=0.3)

    fig.tight_layout()
    out = os.path.join(PLOTS_DIR, 'hw4_part_a_throughput.png')
    fig.savefig(out)
    plt.close(fig)
    print(f'Saved {out}')


def plot_part_a_latency(rows):
    configs = [('3', '3'), ('4', '2'), ('5', '1')]
    config_labels = ['W=3, R=3', 'W=4, R=2', 'W=5, R=1']
    percentiles = ['avgMs', 'p50Ms', 'p95Ms', 'p99Ms']
    pct_labels = ['avg', 'p50', 'p95', 'p99']
    colors = ['#60A5FA', '#34D399', '#FBBF24', '#EF4444']

    all_rows = find_rows(rows, mode='leaderless', quorumMode='strict',
                         operationType='ALL', totalOps='300',
                         keySpace='100', putRatio='0.800')

    x = np.arange(len(configs))
    width = 0.20
    n = len(percentiles)

    fig, ax = plt.subplots(figsize=(10, 5.5))
    for i, (pct, label, color) in enumerate(zip(percentiles, pct_labels, colors)):
        vals = []
        for w, r in configs:
            row = find_row(all_rows, W=w, R=r)
            vals.append(float(row[pct]) if row else 0.0)
        bars = ax.bar(x + i * width - (n - 1) * width / 2, vals, width,
                      label=label, color=color, edgecolor='white')
        for bar, val in zip(bars, vals):
            ax.text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 0.01,
                    f'{val:.2f}', ha='center', va='bottom', fontsize=8)

    ax.set_xlabel('Quorum Configuration')
    ax.set_ylabel('Latency (ms)')
    ax.set_title('Part A: Latency Percentiles by Quorum Config (write-heavy, 80% PUT)')
    ax.set_xticks(x)
    ax.set_xticklabels(config_labels)
    ax.legend(loc='upper right')
    ax.set_ylim(0, ax.get_ylim()[1] * 1.18)
    ax.grid(axis='y', alpha=0.3)

    fig.tight_layout()
    out = os.path.join(PLOTS_DIR, 'hw4_part_a_latency.png')
    fig.savefig(out)
    plt.close(fig)
    print(f'Saved {out}')


def plot_part_b_strict_vs_sloppy():
    data = {
        'Strict W=4': {
            'throughput': 1.178,
            'errors_pct': 84.7,
            'avg_ms': 848.6,
            'p95_ms': 1507.8,
        },
        'Sloppy W=4': {
            'throughput': 1.326,
            'errors_pct': 33.0,
            'avg_ms': 754.3,
            'p95_ms': 1509.4,
        },
    }

    modes = list(data.keys())
    colors = ['#EF4444', '#10B981']

    fig, axes = plt.subplots(1, 3, figsize=(14, 5))

    err_vals = [data[m]['errors_pct'] for m in modes]
    bars = axes[0].bar(modes, err_vals, color=colors, edgecolor='white', width=0.55)
    for bar, val in zip(bars, err_vals):
        axes[0].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 1.5,
                     f'{val:.1f}%', ha='center', va='bottom', fontsize=11, fontweight='bold')
    axes[0].set_ylabel('Error rate (%)')
    axes[0].set_title('Error Rate')
    axes[0].set_ylim(0, max(err_vals) * 1.22)
    axes[0].grid(axis='y', alpha=0.3)

    tp_vals = [data[m]['throughput'] for m in modes]
    bars = axes[1].bar(modes, tp_vals, color=colors, edgecolor='white', width=0.55)
    for bar, val in zip(bars, tp_vals):
        axes[1].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 0.02,
                     f'{val:.2f}', ha='center', va='bottom', fontsize=11, fontweight='bold')
    axes[1].set_ylabel('Throughput (ops/sec)')
    axes[1].set_title('Throughput')
    axes[1].set_ylim(0, max(tp_vals) * 1.22)
    axes[1].grid(axis='y', alpha=0.3)

    lat_vals = [data[m]['avg_ms'] for m in modes]
    bars = axes[2].bar(modes, lat_vals, color=colors, edgecolor='white', width=0.55)
    for bar, val in zip(bars, lat_vals):
        axes[2].text(bar.get_x() + bar.get_width() / 2, bar.get_height() + 15,
                     f'{val:.0f} ms', ha='center', va='bottom', fontsize=11, fontweight='bold')
    axes[2].set_ylabel('Avg Latency (ms)')
    axes[2].set_title('Avg Latency')
    axes[2].set_ylim(0, max(lat_vals) * 1.22)
    axes[2].grid(axis='y', alpha=0.3)

    fig.suptitle('Part B: Strict vs Sloppy Quorum (W=4, 2 home replicas down, write-heavy)',
                 fontsize=13, fontweight='bold', y=1.02)
    fig.tight_layout()
    out = os.path.join(PLOTS_DIR, 'hw4_part_b_strict_vs_sloppy.png')
    fig.savefig(out, bbox_inches='tight')
    plt.close(fig)
    print(f'Saved {out}')


def plot_part_c_recovery():
    phases = ['Before wipe\n(10 keys)', 'After wipe\n(empty store)', 'After AE\n(10 keys restored)']
    nodes = ['n01', 'n02', 'n03', 'n04', 'n05']

    state_matrix = np.array([
        [0, 0, 0, 1, 1],
        [0, 0, 2, 1, 1],
        [0, 0, 0, 0, 0],
    ])

    state_labels = {
        0: 'root=f963c87e…\n(primary)',
        1: 'root=c000909c…\n(lagging)',
        2: 'root=ce47b6a1…\n(empty)',
    }
    cmap_colors = {0: '#10B981', 1: '#FBBF24', 2: '#EF4444'}

    fig, ax = plt.subplots(figsize=(11, 5.5))

    n_phases, n_nodes = state_matrix.shape
    cell_width, cell_height = 1.0, 0.8

    for i in range(n_phases):
        for j in range(n_nodes):
            state = state_matrix[i, j]
            color = cmap_colors[state]
            rect = plt.Rectangle((j, n_phases - 1 - i), cell_width, cell_height,
                                 facecolor=color, edgecolor='white', linewidth=2)
            ax.add_patch(rect)
            ax.text(j + cell_width / 2, n_phases - 1 - i + cell_height / 2,
                    state_labels[state], ha='center', va='center',
                    fontsize=8.5, fontweight='bold', color='white')

    ax.set_xlim(-0.1, n_nodes + 0.1)
    ax.set_ylim(-0.3, n_phases)
    ax.set_xticks([j + cell_width / 2 for j in range(n_nodes)])
    ax.set_xticklabels(nodes, fontsize=11)
    ax.set_yticks([n_phases - 1 - i + cell_height / 2 for i in range(n_phases)])
    ax.set_yticklabels(phases, fontsize=10)

    ax.set_xlabel('Home Replica', fontsize=11)
    ax.set_title('Part C: Merkle Root Evolution During Wipe + Anti-Entropy Recovery',
                 fontsize=12, fontweight='bold', pad=12)
    ax.set_aspect('equal', adjustable='box')
    for spine in ax.spines.values():
        spine.set_visible(False)
    ax.tick_params(length=0)

    info_text = ('Anti-entropy recovered:\n'
                 '  n03 ← n01: 60 records (full restore)\n'
                 '  n04 ← n01: 50 records (lag fixed)\n'
                 '  n05 ← n01: 50 records (lag fixed)\n'
                 '  Total synced: 160 records')
    ax.text(n_nodes + 0.3, 1.0, info_text, fontsize=10, va='center',
            bbox=dict(boxstyle='round,pad=0.6', facecolor='#F3F4F6', edgecolor='#9CA3AF'))

    fig.tight_layout()
    out = os.path.join(PLOTS_DIR, 'hw4_part_c_recovery.png')
    fig.savefig(out, bbox_inches='tight')
    plt.close(fig)
    print(f'Saved {out}')


def main():
    rows = load_csv()
    print(f'Loaded {len(rows)} rows')
    plot_part_a_throughput(rows)
    plot_part_a_latency(rows)
    plot_part_b_strict_vs_sloppy()
    plot_part_c_recovery()


if __name__ == '__main__':
    main()
