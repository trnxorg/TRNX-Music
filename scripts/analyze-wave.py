#!/usr/bin/env python3
"""
Анализатор телеметрии OurWave (`ourwave_trace.jsonl`) и графа схожести (`artist_similarity.json`).
Запуск:
    python3 scripts/analyze-wave.py "путь к папке TRNX Music"
"""

import collections
import datetime
import json
import os
import statistics
import sys
from pathlib import Path


def default_base_dir() -> Path:
    if len(sys.argv) > 1:
        return Path(sys.argv[1]).expanduser()
    return Path.home() / "Music" / "TRNX Music"


def fmt_ts(ts_ms: int) -> str:
    if not ts_ms:
        return "?"
    return datetime.datetime.fromtimestamp(ts_ms / 1000.0).strftime("%Y-%m-%d %H:%M:%S")


def load_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    items = []
    with path.open(encoding="utf-8", errors="replace") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                items.append(json.loads(line))
            except json.JSONDecodeError:
                continue
    return items


def analyze_trace(events: list[dict]) -> None:
    if not events:
        print("Трейс ourwave_trace.jsonl пока пуст. Перезапустите приложение и послушайте Нашу Волну.")
        return

    batches = [e for e in events if e.get("event") == "batch"]
    outcomes = [e for e in events if e.get("event") == "outcome"]
    starts = [e for e in events if e.get("event") == "session_start"]

    ts_all = [e.get("ts", 0) for e in events if e.get("ts")]
    print("=== ОБЩАЯ СВОДКА OURWAVE TRACE ===")
    print(f"Период: {fmt_ts(min(ts_all))} -> {fmt_ts(max(ts_all))}")
    print(f"Событий: {len(events)} (сессий={len(starts)}, батчей={len(batches)}, исходов={len(outcomes)})")

    sources = collections.Counter(b.get("source") for b in batches)
    fallbacks = sum(1 for b in batches if b.get("isFallback"))
    print(f"Источники батчей: {dict(sources)}, фоллбэков: {fallbacks}")

    # Разбивка на сессии по session_start или разрыву > 30 мин
    sessions: list[list[dict]] = []
    cur: list[dict] = []
    last_ts = 0
    for ev in events:
        ts = ev.get("ts", 0)
        if ev.get("event") == "session_start" or (last_ts and ts - last_ts > 30 * 60_000):
            if cur:
                sessions.append(cur)
            cur = [ev]
        else:
            cur.append(ev)
        if ts:
            last_ts = ts
    if cur:
        sessions.append(cur)

    # Метрика 1: Time-to-Vibe (число скипов до первого POSITIVE_VIBE / LIKED в сессии)
    ttv_list = []
    shift_recoveries = []
    for sess in sessions:
        sess_outcomes = [e for e in sess if e.get("event") == "outcome"]
        if not sess_outcomes:
            continue
        skips = 0
        found = False
        for o in sess_outcomes:
            v = o.get("verdict")
            if v in ("POSITIVE_VIBE", "LIKED"):
                ttv_list.append(skips)
                found = True
                break
            elif v == "SKIP_NOT_IN_MOOD":
                skips += 1
        # Метрика 3: Shift recovery (сколько треков до POSITIVE после смены настроения)
        waiting_recovery = False
        rec_steps = 0
        for o in sess_outcomes:
            if waiting_recovery:
                if o.get("verdict") in ("POSITIVE_VIBE", "LIKED"):
                    shift_recoveries.append(rec_steps)
                    waiting_recovery = False
                elif o.get("verdict") == "SKIP_NOT_IN_MOOD":
                    rec_steps += 1
            if o.get("action") == "rebuild_tail" and "смена настроения" in (o.get("reason") or ""):
                waiting_recovery = True
                rec_steps = 0

    # Метрика 2: Hit rate по фазам (EXPLORING vs LOCKED)
    by_phase = collections.defaultdict(lambda: collections.Counter())
    for o in outcomes:
        ph = o.get("phaseBefore", "UNKNOWN")
        by_phase[ph][o.get("verdict", "UNKNOWN")] += 1

    print("\n=== КЛЮЧЕВЫЕ МЕТРИКИ КАЧЕСТВА ===")
    if ttv_list:
        print(
            f"1. Time-to-Vibe (скипов до 1-го попадания): "
            f"медиана={statistics.median(ttv_list):.1f}, среднее={statistics.mean(ttv_list):.2f} (сессий={len(ttv_list)})"
        )
    else:
        print("1. Time-to-Vibe: недостаточно данных")

    for ph in ("EXPLORING", "LOCKED"):
        c = by_phase.get(ph, collections.Counter())
        tot = sum(c.values())
        if tot:
            pos = c["POSITIVE_VIBE"] + c["LIKED"]
            skp = c["SKIP_NOT_IN_MOOD"]
            neu = c["NEUTRAL"]
            print(
                f"2. Фаза {ph:9s}: hit_rate={pos*100/tot:5.1f}% "
                f"(pos={pos}, neutral={neu}, skip={skp}, всего={tot})"
            )

    if shift_recoveries:
        print(
            f"3. Shift recovery (скипов после смены настроения до попадания): "
            f"медиана={statistics.median(shift_recoveries):.1f}, среднее={statistics.mean(shift_recoveries):.2f} (эпизодов={len(shift_recoveries)})"
        )

    # Метрика 4: Утечки cooledArtists в выдачу батча
    leaks = []
    score_by_track_id: dict[str, tuple[dict, dict]] = {}
    for b in batches:
        cooled = set(a.lower() for a in (b.get("cooledArtists") or []))
        for item in b.get("picked") or []:
            score_by_track_id[item.get("id", "")] = (b, item)
            primary = (item.get("artist") or "").split(",")[0].strip().lower()
            if primary and primary in cooled:
                leaks.append((b.get("ts", 0), primary, item.get("title"), item.get("score"), item))
    print(f"4. Утечки cooledArtists в батч: {len(leaks)}")
    for ts, art, title, sc, item in leaks[:5]:
        print(f"   - {fmt_ts(ts)}: {art} — {title} (score={sc}, artistW={item.get('artistW')}, moodW={item.get('moodW')})")

    # Метрика 5: Средний вклад компонентов скора у POSITIVE vs SKIP
    comp_keys = ("score", "artistW", "genreW", "moodW", "graphPos", "graphCool", "modeW", "cooldownW", "jitter")
    pos_comps = collections.defaultdict(list)
    skip_comps = collections.defaultdict(list)
    locked_misses = []

    for o in outcomes:
        pair = score_by_track_id.get(o.get("trackId", ""))
        verdict = o.get("verdict")
        if pair:
            batch_ctx, item = pair
            target = pos_comps if verdict in ("POSITIVE_VIBE", "LIKED") else (skip_comps if verdict == "SKIP_NOT_IN_MOOD" else None)
            if target is not None:
                for k in comp_keys:
                    val = item.get(k)
                    if isinstance(val, (int, float)):
                        target[k].append(val)
            if verdict == "SKIP_NOT_IN_MOOD" and o.get("phaseBefore") == "LOCKED":
                locked_misses.append((o, batch_ctx, item))

    if pos_comps["score"] and skip_comps["score"]:
        print("\n=== ВКЛАД КОМПОНЕНТОВ СКОРА (POSITIVE vs SKIP) ===")
        for k in comp_keys:
            p_avg = statistics.mean(pos_comps[k]) if pos_comps[k] else 0.0
            s_avg = statistics.mean(skip_comps[k]) if skip_comps[k] else 0.0
            print(f"  {k:10s}: POSITIVE={p_avg:+6.2f}  |  SKIP={s_avg:+6.2f}  |  delta={p_avg - s_avg:+6.2f}")

    # Топ промахов в LOCKED для разбора с пользователем
    if locked_misses:
        print(f"\n=== ТОП ПРОМАХОВ В ФАЗЕ LOCKED (показано до 8 из {len(locked_misses)}) ===")
        for o, b, item in locked_misses[-8:]:
            lst_s = (o.get("listenedMs") or 0) / 1000.0
            dur_s = (o.get("durationMs") or 0) / 1000.0
            anchors = ", ".join((b.get("positiveAnchors") or [])[:3]) or "—"
            print(
                f"  [{fmt_ts(o.get('ts', 0))}] SKIP {o.get('artist')} — {o.get('title')} "
                f"({lst_s:.0f}/{dur_s:.0f}с, seed={o.get('originSeed')})"
            )
            print(f"     Якоря вайба: {anchors}")
            print(
                f"     Скор={item.get('score')} (artist={item.get('artistW')}, graph+={item.get('graphPos')}, "
                f"graph-={item.get('graphCool')}, mood={item.get('moodW')}, mode={item.get('modeW')}, "
                f"cool={item.get('cooldownW')}, jitter={item.get('jitter')})"
            )

    # Статистика по originSeed (самые провальные сиды)
    seed_stats = collections.defaultdict(lambda: [0, 0])
    for o in outcomes:
        s = o.get("originSeed")
        if not s:
            continue
        if o.get("verdict") in ("POSITIVE_VIBE", "LIKED"):
            seed_stats[s][0] += 1
        elif o.get("verdict") == "SKIP_NOT_IN_MOOD":
            seed_stats[s][1] += 1
    bad_seeds = [(s, p, sk) for s, (p, sk) in seed_stats.items() if sk >= 2 and sk > p]
    bad_seeds.sort(key=lambda x: -(x[2] - x[1]))
    if bad_seeds:
        print("\n=== САМЫЕ ПРОВАЛЬНЫЕ СИДЫ ===")
        for s, p, sk in bad_seeds[:8]:
            print(f"  {s:26s}: pos={p}, skip={sk}")


def analyze_graph_health(base_dir: Path) -> None:
    sim_path = base_dir / "playlists" / "artist_similarity.json"
    likes_path = base_dir / "playlists" / "liked_tracks.json"
    if not sim_path.exists():
        return
    with sim_path.open(encoding="utf-8") as f:
        edges = json.load(f).get("edges", {})
    missing_rev = sum(1 for a, nbrs in edges.items() for b in nbrs if b not in edges or a not in edges[b])
    total_dir = sum(len(v) for v in edges.values())
    print("\n=== ЗДОРОВЬЕ ГРАФА СХОЖЕСТИ ===")
    print(f"Узлов: {len(edges)}/1800, направленных рёбер: {total_dir}, однонаправленных: {missing_rev}")
    if likes_path.exists():
        with likes_path.open(encoding="utf-8") as f:
            likes = json.load(f).get("entries", [])
        liked_artists = {e.get("artist", "").split(",")[0].strip().lower() for e in likes if e.get("artist")}
        covered = len(liked_artists & set(edges.keys()))
        print(f"Покрытие лайкнутых артистов в ядре графа: {covered}/{len(liked_artists)} ({covered*100/max(1,len(liked_artists)):.1f}%)")


def analyze_track_stats(base_dir: Path) -> None:
    stats_path = base_dir / "playlists" / "track_play_stats.json"
    if not stats_path.exists():
        return
    with stats_path.open(encoding="utf-8") as f:
        entries = json.load(f).get("entries", [])
    now_ms = int(datetime.datetime.now().timestamp() * 1000)
    fatigued = 0
    rediscovery = 0
    for e in entries:
        comp = e.get("completedCount", 0)
        skips = e.get("skipCount", 0)
        last_played = e.get("lastPlayedAt", 0)
        last_skip = e.get("lastSkippedAt", 0)
        age_days = max(0, now_ms - last_played) / 86_400_000.0 if last_played else 9999.0
        eff_recent = (e.get("decayedRecentPlays", 0.0) or 0.0) * (0.5 ** (age_days / 7.0)) if last_played else 0.0
        if comp >= 3 and (eff_recent >= 2.5 or age_days * 24.0 < 72.0):
            fatigued += 1
        days_since_skip = max(0, now_ms - last_skip) / 86_400_000.0 if last_skip else 9999.0
        if comp >= 3 and skips <= comp and age_days >= 21.0 and days_since_skip >= 14.0:
            rediscovery += 1
    print("\n=== ДОЛГОСРОЧНАЯ СТАТИСТИКА ТРЕКОВ ===")
    print(f"Треков в track_play_stats.json: {len(entries)}, в усталости (fatigue): {fatigued}, кандидатов на rediscovery: {rediscovery}")


def analyze_export_file(export_path: Path) -> None:
    with export_path.open(encoding="utf-8") as f:
        data = json.load(f)
    summary = data.get("summary") or {}
    print(f"=== АНАЛИЗ ЭКСПОРТА OURWAVE ({export_path.name}) ===")
    print(
        f"Артистов в графе: {summary.get('graphArtistCount')}, связей: {summary.get('graphEdgeCount')}, "
        f"покрытие лайков: {summary.get('likedArtistsCovered')}/{summary.get('likedArtistsTotal')}"
    )
    print(
        f"Треков в статистике: {summary.get('totalTrackedTracks')}, дослушиваний: {summary.get('totalCompletedPlays')}, "
        f"лайков: {summary.get('likesCount')}, повторно дослушанных треков без лайка: {summary.get('softLikesCount')}"
    )
    trace_lines = data.get("traceEvents") or []
    events = []
    for line in trace_lines:
        try:
            events.append(json.loads(line))
        except json.JSONDecodeError:
            continue
    if events:
        print()
        analyze_trace(events)


def main() -> None:
    base_dir = default_base_dir()
    if base_dir.is_file() and base_dir.suffix.lower() == ".json":
        analyze_export_file(base_dir)
        return
    trace_path = base_dir / "playlists" / "ourwave_trace.jsonl"
    events = load_jsonl(trace_path)
    analyze_trace(events)
    analyze_graph_health(base_dir)
    analyze_track_stats(base_dir)


if __name__ == "__main__":
    main()
