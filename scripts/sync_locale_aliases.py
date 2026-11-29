#!/usr/bin/env python3
"""Synchronize explicit English and Simplified Chinese locale alias resources.

Ensures:
- values/strings.xml and values-en/strings.xml stay identical (intercepts [en-*, zh-*] on Android)
- values-zh/strings.xml mirrors into zh region/script variants so zh-TW/zh-HK/zh-SG/zh-Hant
  never leak Traditional Chinese strings from support libraries or host resolution.
"""
import os
import shutil

RES_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app", "src", "main", "res")
EN_SRC = os.path.join(RES_DIR, "values", "strings.xml")
ZH_SRC = os.path.join(RES_DIR, "values-zh", "strings.xml")

ZH_ALIASES = [
    "values-zh-rCN",
    "values-zh-rSG",
    "values-zh-rTW",
    "values-zh-rHK",
    "values-zh-rMO",
    "values-b+zh+Hans",
    "values-b+zh+Hant",
]


def main():
    en_dst = os.path.join(RES_DIR, "values-en", "strings.xml")
    os.makedirs(os.path.dirname(en_dst), exist_ok=True)
    shutil.copyfile(EN_SRC, en_dst)

    for alias in ZH_ALIASES:
        dst = os.path.join(RES_DIR, alias, "strings.xml")
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copyfile(ZH_SRC, dst)
    print(f"Synced values-en and {len(ZH_ALIASES)} zh locale aliases successfully.")


if __name__ == "__main__":
    main()
