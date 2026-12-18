import json, re, sys, datetime
from zoneinfo import ZoneInfo
KYIV = ZoneInfo("Europe/Kyiv")
URL = "https://www.dtek-krem.com.ua/ua/shutdowns"


def fetch_html():
    from playwright.sync_api import sync_playwright
    with sync_playwright() as p:
        b = p.chromium.launch()
        page = b.new_page(locale="uk-UA", user_agent="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
        page.goto(URL, wait_until="domcontentloaded", timeout=60000)
        page.wait_for_timeout(6000)
        html = page.content()
        b.close()
    return html


def find_fact(html):
    m = re.search(r"DisconSchedule\.fact\s*=\s*", html)
    if not m:
        return None
    dec = json.JSONDecoder()
    obj, _ = dec.raw_decode(html[m.end():])
    return obj


def ranges(hours):
    # hours: {"1": "yes"|"no"|"first"|"second"|"maybe"|..., ... "24"}; hour h = (h-1):00..h:00
    slots = [False] * 48
    for h, v in hours.items():
        i = (int(h) - 1) * 2
        if v == "no":
            slots[i] = slots[i + 1] = True
        elif v == "first":
            slots[i] = True
        elif v == "second":
            slots[i + 1] = True
    out, start = [], None
    for i, off in enumerate(slots + [False]):
        if off and start is None:
            start = i
        if not off and start is not None:
            out.append([start * 30, i * 30])
            start = None
    return out


def convert(fact):
    out = {"updated": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
           "source": URL, "queues": {}}
    for ts, queues in (fact.get("data") or {}).items():
        day = datetime.datetime.fromtimestamp(int(ts), KYIV).strftime("%Y-%m-%d")
        for key, hours in queues.items():
            q = key.replace("GPV", "")
            out["queues"].setdefault(q, {})[day] = ranges(hours)
    return out


if __name__ == "__main__":
    html = fetch_html()
    fact = find_fact(html)
    if not fact:
        open("debug.html", "w", encoding="utf-8").write(html)  # лише для налагодження, у репозиторій не потрапляє
        print("Не знайшов DisconSchedule.fact: сайт заблокував або змінив формат")
        sys.exit(1)
    res = convert(fact)
    if not res["queues"]:
        print("Порожні дані")
        sys.exit(1)
    json.dump(res, open("schedule.json", "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("Готово:", len(res["queues"]), "черг")
