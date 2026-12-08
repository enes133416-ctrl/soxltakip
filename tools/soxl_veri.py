#!/usr/bin/env python3
"""
SOXLB Takip — tabletteki veriyi bilgisayara çeken yardımcı (yalnızca Python standart kütüphanesi).

Bilgisayar Tailscale'e bağlı olmalı. Tabletin adresi SOXL_URL ile değiştirilebilir.
Şifre sırasıyla: SOXL_SIFRE ortam değişkeni → depo kökündeki .soxl_sifre dosyası → sorulur.
(.soxl_sifre ve indirilen veri/ klasörü git'e girmez.)

Örnekler:
  python tools/soxl_veri.py durum
  python tools/soxl_veri.py indir --gun 2026-12-08                # o günün tüm CSV'leri
  python tools/soxl_veri.py indir --son 6 --tur summary trades     # son 6 saat
  python tools/soxl_veri.py indir --bas "2026-12-08 21:00" --bit "2026-12-09 01:00"
  python tools/soxl_veri.py analiz --son 24                       # sunucudaki analiz (JSON)
  python tools/soxl_veri.py json /api/gaps --gun 2026-12-08
  python tools/soxl_veri.py gunluk                                 # kayıt günlüğü

Zamanlar Türkiye saatidir (UTC+3). API'de from/to Unix saniyesidir.
"""
import argparse
import getpass
import gzip
import http.cookiejar
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone

KOK = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TR = timezone(timedelta(hours=3))
VARSAYILAN_URL = "http://100.125.244.57:8000"
TURLER = ["summary", "trades", "walls", "klines"]


class Istemci:
    def __init__(self, url):
        self.url = url.rstrip("/")
        self.cj = http.cookiejar.MozillaCookieJar(os.path.join(KOK, ".soxl_oturum"))
        try:
            self.cj.load(ignore_discard=True, ignore_expires=True)
        except (OSError, http.cookiejar.LoadError):
            pass
        self.op = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.cj),
            urllib.request.ProxyHandler({}),  # Tailscale adresine doğrudan git
        )

    def _istek(self, yol, veri=None, zaman_asimi=120):
        req = urllib.request.Request(self.url + yol, data=veri, headers={"Accept-Encoding": "gzip"})
        r = self.op.open(req, timeout=zaman_asimi)
        govde = r.read()
        if r.headers.get("Content-Encoding") == "gzip":
            govde = gzip.decompress(govde)
        return govde

    def giris(self):
        sifre = os.environ.get("SOXL_SIFRE")
        dosya = os.path.join(KOK, ".soxl_sifre")
        if not sifre and os.path.exists(dosya):
            sifre = open(dosya, encoding="utf-8").read().strip()
        if not sifre:
            sifre = getpass.getpass("Dashboard şifresi: ")
        try:
            self._istek("/api/login", urllib.parse.urlencode({"password": sifre}).encode())
        except urllib.error.HTTPError as e:
            sys.exit("Giriş başarısız: " + e.read().decode("utf-8", "replace"))
        self.cj.save(ignore_discard=True, ignore_expires=True)

    def al(self, yol, **parametre):
        q = ("?" + urllib.parse.urlencode(parametre)) if parametre else ""
        for deneme in range(2):
            try:
                return self._istek(yol + q)
            except urllib.error.HTTPError as e:
                if e.code == 401 and deneme == 0:
                    self.giris()
                    continue
                raise
            except urllib.error.URLError as e:
                sys.exit(f"Tablete ulaşılamadı ({self.url}): {e.reason}\n"
                         "Bu bilgisayarda Tailscale açık mı ve tablet 'Connected' mı?")


def aralik(a):
    """Komut satırından (from, to) Unix saniyesi üretir."""
    simdi = int(datetime.now(timezone.utc).timestamp())
    if a.gun:
        g = datetime.strptime(a.gun, "%Y-%m-%d").replace(tzinfo=TR)
        f = int(g.timestamp())
        return f, min(f + 86399, simdi)
    if a.bas:
        f = int(datetime.strptime(a.bas, "%Y-%m-%d %H:%M").replace(tzinfo=TR).timestamp())
        t = int(datetime.strptime(a.bit, "%Y-%m-%d %H:%M").replace(tzinfo=TR).timestamp()) if a.bit else simdi
        return f, t
    return simdi - int(a.son * 3600), simdi


def etiket(ts):
    return datetime.fromtimestamp(ts, TR).strftime("%Y%m%d-%H%M")


def main():
    p = argparse.ArgumentParser(description="SOXLB Takip veri indirici")
    p.add_argument("--url", default=os.environ.get("SOXL_URL", VARSAYILAN_URL))
    alt = p.add_subparsers(dest="komut", required=True)

    def zaman_ekle(sp):
        sp.add_argument("--gun", help="YYYY-AA-GG (Türkiye saati, tüm gün)")
        sp.add_argument("--bas", help='"YYYY-AA-GG SS:DD" başlangıç')
        sp.add_argument("--bit", help='"YYYY-AA-GG SS:DD" bitiş (yoksa şimdi)')
        sp.add_argument("--son", type=float, default=1.0, help="son N saat (varsayılan 1)")

    alt.add_parser("durum")
    alt.add_parser("gunluk")
    sp = alt.add_parser("indir"); zaman_ekle(sp)
    sp.add_argument("--tur", nargs="+", default=TURLER, choices=TURLER)
    sp.add_argument("--klasor", default=os.path.join(KOK, "veri"))
    sp = alt.add_parser("analiz"); zaman_ekle(sp)
    sp = alt.add_parser("json"); sp.add_argument("yol"); zaman_ekle(sp)
    a = p.parse_args()

    c = Istemci(a.url)
    if a.komut == "durum":
        print(json.dumps(json.loads(c.al("/api/status")), ensure_ascii=False, indent=1))
    elif a.komut == "gunluk":
        for l in json.loads(c.al("/api/logs")).get("logs", []):
            print(l)
    elif a.komut == "analiz":
        f, t = aralik(a)
        print(json.dumps(json.loads(c.al("/api/analysis", **{"from": f, "to": t})), ensure_ascii=False, indent=1))
    elif a.komut == "json":
        f, t = aralik(a)
        print(json.dumps(json.loads(c.al(a.yol, **{"from": f, "to": t})), ensure_ascii=False, indent=1))
    elif a.komut == "indir":
        f, t = aralik(a)
        os.makedirs(a.klasor, exist_ok=True)
        for tur in a.tur:
            # Büyük aralıkları günlük parçalarla indir, tek dosyada birleştir
            yol = os.path.join(a.klasor, f"{tur}_{etiket(f)}_{etiket(t)}.csv")
            satir = 0
            with open(yol, "w", encoding="utf-8", newline="") as out:
                bas, ilk = f, True
                while bas <= t:
                    son = min(bas + 86399, t)
                    metin = c.al("/api/csv", type=tur, **{"from": bas, "to": son}).decode("utf-8")
                    satirlar = metin.splitlines(keepends=True)
                    if not ilk:
                        satirlar = satirlar[1:]  # başlık tekrar etmesin
                    out.writelines(satirlar)
                    satir += len(satirlar) - (1 if ilk else 0)
                    ilk, bas = False, son + 1
            print(f"{tur}: {satir} satır → {yol}")


if __name__ == "__main__":
    main()
