"""Summarize local frame,ns CSV captures with optional time-aligned nvidia-smi samples."""
import argparse
import csv
from datetime import datetime
import json
from math import ceil
from pathlib import Path
import re
from statistics import fmean, quantiles


def summarize(directory):
    text = (directory / "validation.log").read_text(encoding="utf-8-sig")
    samples = []
    if (directory / "gpu.csv").is_file():
        with (directory / "gpu.csv").open(encoding="utf-8-sig") as stream:
            for row in csv.reader(stream):
                if not row:
                    continue
                timestamp = datetime.strptime(row[0], "%Y/%m/%d %H:%M:%S.%f").timestamp()
                samples.append((round(timestamp * 1000), float(row[1]), float(row[2])))
    result = {}
    for match in re.finditer(r" MEASURED ([\w-]+) from=(\d+) to=(\d+) frames=(\d+)", text):
        tag = match[1]
        start, end, count = map(int, match.groups()[1:])
        with (directory / (tag + ".csv")).open(encoding="utf-8-sig") as stream:
            frames = sorted(int(row["ns"]) / 1e6 for row in csv.DictReader(stream))
        if len(frames) != count or not frames or frames[0] <= 0:
            raise ValueError(f"Invalid or incomplete frame capture for {tag}")
        metrics = dict(frames=count, fps=1000 / fmean(frames),
                       low1=1000 / fmean(frames[-ceil(count / 100):]), worstMs=frames[-1],
                       over50=sum(t > 50 for t in frames))
        cuts = quantiles(frames, n=100, method="inclusive") if count > 1 else frames * 99
        for p in (50, 95, 99):
            metrics[f"P{p}"] = cuts[p - 1]
        gpu = [row for row in samples if start <= row[0] <= end]
        if gpu:
            metrics.update(gpuSamples=len(gpu), gpuMean=fmean(row[1] for row in gpu),
                           vramPeakMiB=max(row[2] for row in gpu))
        result[tag] = {key: round(value, 3) for key, value in metrics.items()}
    if not result:
        raise ValueError("Missing MEASURED time ranges")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    print(json.dumps(summarize(parser.parse_args().directory), indent=2))
