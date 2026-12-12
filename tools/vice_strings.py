#!/usr/bin/env python3
"""Vice-сборка: «Cloud Pass» → «Vice Pass» во всех строках ресурсов APK (resources.arsc), без второй сборки Gradle.

Vice-APK делается из Cloud-APK (tools/sign_and_brand.sh): brand_apk.py меняет brand.json, ярлык и имя <application>,
но строки ресурсов остаются Cloud — служба автозаполнения в настройках Android («Cloud Pass»), клавиатура
«Magikeyboard (Cloud Pass)», поставщик учётных данных, заголовки, уведомления. Этот шаг правит их на месте:
«Vice Pass» на один символ короче «Cloud Pass», поэтому новая строка всегда влезает в старое место пула
(длина в заголовке строки уменьшается, хвост — нули), смещения и остальной файл не меняются.

  tools/vice_strings.py in.apk out.apk        # out.apk без подписи: подписать тем же ключом (sign_and_brand.sh)
  tools/vice_strings.py --check some.apk      # только показать, сколько строк ещё с «Cloud Pass»

Меняется только целое имя («iCloud Passwords» остаётся). Не трогаем строки, где уже есть «Vice Pass» («Cloud Pass и Vice Pass — …» в «О программе»), и строки со стилями
(<b>…</b>: позиции стилей сдвинулись бы) — такие только перечисляются.
"""
import re
import struct
import sys
import zipfile

OLD, NEW = 'Cloud Pass', 'Vice Pass'
# только целое имя: «iCloud Passwords» (подсказка про Apple) не трогаем — иначе выходит «iVice Passwords»
# (окончания после имени — эстонский «Cloud Passl», баскский «Cloud Passen» — меняем вместе с именем)
NAME = re.compile(r'(?<![A-Za-zА-Яа-яЁё0-9])Cloud Pass(?!word)')


def _len8(b, p):
    n = b[p]
    if n & 0x80:
        return ((n & 0x7F) << 8) | b[p + 1], 2
    return n, 1


def _len16(b, p):
    n = struct.unpack_from('<H', b, p)[0]
    if n & 0x8000:
        return ((n & 0x7FFF) << 16) | struct.unpack_from('<H', b, p + 2)[0], 4
    return n, 2


def _put8(b, p, n, width):
    if width == 1:
        assert n < 0x80
        b[p] = n
    else:
        b[p] = 0x80 | (n >> 8)
        b[p + 1] = n & 0xFF


def _put16(b, p, n, width):
    if width == 2:
        assert n < 0x8000
        struct.pack_into('<H', b, p, n)
    else:
        struct.pack_into('<HH', b, p, 0x8000 | (n >> 16), n & 0xFFFF)


def patch_arsc(data, apply=True):
    """Возвращает (новые байты, заменено, пропущено со стилями)."""
    b = bytearray(data)
    t, hs, _size = struct.unpack_from('<HHI', b, 0)
    if t != 0x0002:
        raise SystemExit('resources.arsc: не таблица ресурсов')
    off = hs  # первый кусок после заголовка таблицы — общий пул строк значений
    ct, chs, csize, count, style_count, flags, s_start, _ = struct.unpack_from('<HHIIIIII', b, off)
    if ct != 0x0001:
        raise SystemExit('resources.arsc: нет пула строк')
    utf8 = bool(flags & 0x100)
    offs = struct.unpack_from('<%dI' % count, b, off + chs)
    changed, styled = 0, []
    for i, o in enumerate(offs):
        p = off + s_start + o
        if utf8:
            nchars, w1 = _len8(b, p)
            nbytes, w2 = _len8(b, p + w1)
            q = p + w1 + w2
            s = bytes(b[q:q + nbytes]).decode('utf-8', 'replace')
        else:
            nchars, w1 = _len16(b, p)
            q = p + w1
            s = bytes(b[q:q + 2 * nchars]).decode('utf-16-le', 'replace')
        if not NAME.search(s) or NEW in s:
            continue
        if i < style_count:
            styled.append(s)
            continue
        ns = NAME.sub(NEW, s)
        if not apply:
            changed += 1
            continue
        if utf8:
            enc = ns.encode('utf-8')
            n16 = len(ns.encode('utf-16-le')) // 2  # длина в символах UTF-16, как пишет aapt2
            assert len(enc) < nbytes and n16 <= nchars
            _put8(b, p, n16, w1)
            _put8(b, p + w1, len(enc), w2)
            b[q:q + nbytes + 1] = enc + b'\0' * (nbytes + 1 - len(enc))
        else:
            enc = ns.encode('utf-16-le')
            n = len(enc) // 2
            assert n < nchars
            _put16(b, p, n, w1)
            b[q:q + 2 * nchars + 2] = enc + b'\0' * (2 * nchars + 2 - len(enc))
        changed += 1
    return bytes(b), changed, styled


def main():
    a = sys.argv[1:]
    if a and a[0] == '--check':
        with zipfile.ZipFile(a[1]) as z:
            _, n, styled = patch_arsc(z.read('resources.arsc'), apply=False)
        print(f'строк с «{OLD}»: {n}, со стилями (не правятся): {len(styled)}')
        return
    if len(a) != 2:
        raise SystemExit(__doc__)
    src, dst = a
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w') as zout:
        for info in zin.infolist():
            n = info.filename
            data = zin.read(n)
            if n.startswith('META-INF/') and n.split('.')[-1] in ('SF', 'RSA', 'DSA', 'EC', 'MF'):
                continue  # старая подпись — подпишем заново
            if n == 'resources.arsc':
                data, changed, styled = patch_arsc(data)
                print(f'resources.arsc: «{OLD}» → «{NEW}» в {changed} строках')
                for s in styled:
                    print('  со стилем, оставлена:', s[:80].replace('\n', ' '))
                if changed == 0:
                    raise SystemExit('ни одной строки не заменено — это точно Cloud-APK?')
            zi = zipfile.ZipInfo(n, info.date_time)
            zi.compress_type = info.compress_type  # resources.arsc остаётся без сжатия (выравнивает zipalign)
            zi.external_attr = info.external_attr
            zout.writestr(zi, data)


if __name__ == '__main__':
    main()
