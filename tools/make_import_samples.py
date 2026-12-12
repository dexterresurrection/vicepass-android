#!/usr/bin/env python3
"""Синтетические файлы экспорта для проверки импорта Cloud/Vice Pass — ВСЕ данные выдуманы (домены example.*,
пароли Test-…, ключи 2FA тестовые, ключ доступа сгенерирован здесь). Настоящих экспортов здесь нет и быть не должно.

  python3 tools/make_import_samples.py [папка=app/src/test/resources/import-samples]

Пишет файлы и MANIFEST.json (что в каждом должно найтись) — по нему проверяют Android (ImportSamplesTest) и Windows
(internal/vault/import_samples_test.go). Пароль зашифрованных образцов: test-password-123.
Нужен python3-cryptography (Aegis/2FAS с паролем, ключ доступа CXF).
"""
import base64
import hashlib
import io
import json
import os
import struct
import sys
import zipfile

from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives import serialization

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'test', 'resources', 'import-samples')
PW = b'test-password-123'
S1, S2, S3 = 'JBSWY3DPEHPK3PXP', 'GEZDGNBVGY3TQOJQ', 'MFRGGZDFMZTWQ2LK'
# детерминированные «случайные» байты, чтобы файлы не менялись от запуска к запуску
_seed = hashlib.sha256(b'cloudpass-import-samples').digest()


def rnd(n, tag):
    out, i = b'', 0
    while len(out) < n:
        out += hashlib.sha256(_seed + tag.encode() + bytes([i])).digest(); i += 1
    return out[:n]


manifest = {}


def put(name, data, expect):
    p = os.path.join(OUT, name)
    with open(p, 'wb') as f:
        f.write(data if isinstance(data, bytes) else data.encode('utf-8'))
    manifest[name] = expect


def csv(rows):
    def q(v):
        v = str(v)
        return '"' + v.replace('"', '""') + '"' if any(c in v for c in ',"\n;') else v
    return '\r\n'.join(','.join(q(c) for c in r) for r in rows) + '\r\n'


def zbytes(files):
    b = io.BytesIO()
    with zipfile.ZipFile(b, 'w', zipfile.ZIP_DEFLATED) as z:
        for n, d in files.items():
            z.writestr(zipfile.ZipInfo(n, date_time=(2026, 1, 1, 0, 0, 0)), d)  # постоянная дата: файлы не меняются от запуска
    return b.getvalue()


def main():
    os.makedirs(OUT, exist_ok=True)
    # ── пароли: CSV ──
    put('google.csv', csv([['name', 'url', 'username', 'password', 'note'],
                           ['example.com', 'https://example.com/login', 'alice@example.com', 'Test-Pass-G1', 'заметка, с запятой'],
                           ['', 'https://www.example.org/', 'bob', 'Test-Pass-G2', ''],
                           ['android app', 'android://AAAA@com.example.app/', 'carol', 'Test-Pass-G3', '']]),
        {'source': 'Google Менеджер паролей / Chrome', 'count': 3, 'passwords': 3, 'codes': 0,
         'check': {'title': 'example.com', 'username': 'alice@example.com', 'password': 'Test-Pass-G1', 'notes': 'заметка, с запятой'}})
    put('edge.csv', csv([['name', 'url', 'username', 'password', 'note'],
                         ['login.example.net', 'https://login.example.net/', 'dave', 'Test-Pass-E1', '']]),
        {'source': 'Microsoft Edge', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'username': 'dave', 'password': 'Test-Pass-E1'}})
    put('apple.csv', csv([['Title', 'URL', 'Username', 'Password', 'Notes', 'OTPAuth'],
                          ['Example Mail', 'https://mail.example.com/', 'eve', 'Test-Pass-A1', 'note A',
                           f'otpauth://totp/Example%20Mail:eve?secret={S1}&issuer=Example%20Mail'],
                          ['shop.example.com', 'https://shop.example.com/', 'frank', 'Test-Pass-A2', '', '']]),
        {'source': 'Apple Пароли / Safari / iCloud', 'count': 2, 'passwords': 2, 'codes': 1,
         'check': {'title': 'Example Mail', 'password': 'Test-Pass-A1', 'otp_prefix': 'otpauth://'}})
    put('firefox.csv', csv([['url', 'username', 'password', 'httpRealm', 'formActionOrigin', 'guid', 'timeCreated', 'timeLastUsed', 'timePasswordChanged'],
                            ['https://git.example.com', 'grace', 'Test-Pass-F1', '', 'https://git.example.com', '{00000000-0000-0000-0000-000000000001}', '1700000000000', '1700000000000', '1700000000000']]),
        {'source': 'Firefox', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'title': 'git.example.com', 'username': 'grace', 'extra_count': 0}})
    put('yandex.csv', csv([['url', 'username', 'password'], ['https://passport.example.ru/', 'heidi', 'Test-Pass-Y1']]),
        {'source': 'Яндекс Браузер (формат Chromium)', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'title': 'passport.example.ru'}})
    put('bitwarden.csv', csv([['folder', 'favorite', 'type', 'name', 'notes', 'fields', 'reprompt', 'login_uri', 'login_username', 'login_password', 'login_totp'],
                              ['Работа', '', 'login', 'Jira', '', 'PIN: 1234', '0', 'https://jira.example.com', 'ivan', 'Test-Pass-B1', S1],
                              ['', '', 'note', 'Заметка', 'текст заметки', '', '0', '', '', '', '']]),
        {'source': 'Bitwarden CSV', 'count': 2, 'passwords': 1, 'codes': 1, 'check': {'folder': 'Работа', 'password': 'Test-Pass-B1', 'extra': ['PIN', '1234']}})
    put('1password.csv', csv([['Title', 'Url', 'Username', 'Password', 'OTPAuth', 'Favorite', 'Archived', 'Tags', 'Notes'],
                              ['Example Cloud', 'https://cloud.example.com', 'judy', 'Test-Pass-1P1', f'otpauth://totp/Cloud:judy?secret={S2}', 'false', 'false', '', 'n1']]),
        {'source': '1Password CSV', 'count': 1, 'passwords': 1, 'codes': 1, 'check': {'username': 'judy', 'notes': 'n1', 'extra_count': 0}})
    put('lastpass.csv', csv([['url', 'username', 'password', 'totp', 'extra', 'name', 'grouping', 'fav'],
                             ['https://forum.example.com', 'mallory', 'Test-Pass-L1', S3, 'note L', 'Forum', 'Social', '0'],
                             ['http://sn', '', '', '', 'NoteType:Server\nHostname:10.0.0.1', 'Server note', 'Secure Notes', '0']]),
        {'source': 'LastPass', 'count': 2, 'passwords': 1, 'codes': 1, 'check': {'title': 'Forum', 'folder': 'Social', 'notes': 'note L'},
         'check2': {'title': 'Server note', 'url': ''}})
    put('proton.csv', csv([['type', 'name', 'url', 'email', 'username', 'password', 'note', 'totp', 'createTime', 'modifyTime', 'vault'],
                           ['login', 'Example Bank', 'https://bank.example.com', 'niaj@example.com', '', 'Test-Pass-P1', '', f'otpauth://totp/Bank:niaj?secret={S1}', '1700000000', '1700000000', 'Personal'],
                           ['login', 'Example Games', 'https://games.example.com', 'olivia@example.com', 'olivia', 'Test-Pass-P2', 'n', '', '1700000000', '1700000000', 'Personal']]),
        {'source': 'Proton Pass CSV', 'count': 2, 'passwords': 2, 'codes': 1, 'check': {'username': 'niaj@example.com', 'folder': 'Personal'},
         'check2': {'username': 'olivia', 'extra': ['E-mail', 'olivia@example.com']}})
    put('keepassxc.csv', csv([['Group', 'Title', 'Username', 'Password', 'URL', 'Notes', 'TOTP', 'Icon', 'Last Modified', 'Created'],
                              ['Root/Mail', 'Example Webmail', 'peggy', 'Test-Pass-X1', 'https://webmail.example.com', '', f'otpauth://totp/W:peggy?secret={S2}', '0', '2024-01-01T00:00:00Z', '2024-01-01T00:00:00Z']]),
        {'source': 'KeePassXC CSV', 'count': 1, 'passwords': 1, 'codes': 1, 'check': {'folder': 'Root/Mail', 'extra_count': 0}})
    put('roboform.csv', csv([['Name', 'Url', 'MatchUrl', 'Login', 'Pwd', 'Note', 'Folder', 'RfFieldsV2'],
                             ['Example Portal', 'https://portal.example.com', 'https://portal.example.com', 'rupert', 'Test-Pass-R1', '', '/Work', '']]),
        {'source': 'RoboForm', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'username': 'rupert', 'password': 'Test-Pass-R1', 'folder': '/Work'}})
    put('nordpass.csv', csv([['name', 'url', 'username', 'password', 'note', 'cardholdername', 'cardnumber', 'cvc', 'expirydate', 'zipcode', 'folder', 'full_name', 'phone_number', 'email', 'address1', 'address2', 'city', 'country', 'state', 'type'],
                             ['Example Store', 'https://store.example.com', 'sybil', 'Test-Pass-N1', '', '', '', '', '', '', 'Shops', '', '', '', '', '', '', '', '', 'password']]),
        {'source': 'NordPass', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'username': 'sybil', 'folder': 'Shops', 'extra_count': 0}})
    put('kaspersky.csv', csv([['Account name', 'Website', 'Login', 'Password', 'Comment'],
                              ['Example Forum', 'https://forum.example.org', 'trent', 'Test-Pass-KC1', 'c']]),
        {'source': 'Kaspersky CSV', 'count': 1, 'passwords': 1, 'codes': 0, 'check': {'title': 'Example Forum', 'username': 'trent', 'notes': 'c'}})

    # ── пароли: JSON / ZIP / XML / TXT ──
    put('bitwarden.json', json.dumps({'encrypted': False, 'folders': [{'id': 'f1', 'name': 'Банки'}], 'items': [
        {'id': 'i1', 'type': 1, 'name': 'Example Bank', 'folderId': 'f1', 'notes': None, 'favorite': False,
         'fields': [{'name': 'Кодовое слово', 'value': 'тест', 'type': 1}],
         'login': {'username': 'victor', 'password': 'Test-Pass-BJ1', 'totp': f'otpauth://totp/Bank:victor?secret={S1}',
                   'uris': [{'uri': 'https://bank.example.com'}, {'uri': 'https://m.bank.example.com'}]}},
        {'id': 'i2', 'type': 2, 'name': 'Заметка', 'notes': 'секретная заметка', 'folderId': None},
        {'id': 'i3', 'type': 3, 'name': 'Карта', 'card': {'cardholderName': 'TEST USER', 'number': '4111111111111111', 'code': '123',
                                                           'expMonth': '1', 'expYear': '2030', 'brand': 'Visa'}}]}, ensure_ascii=False, indent=2),
        {'source': 'Bitwarden JSON', 'count': 3, 'passwords': 1, 'codes': 1,
         'check': {'folder': 'Банки', 'url': 'https://bank.example.com', 'extra': ['URL 2', 'https://m.bank.example.com']},
         # Windows кладёт второй адрес в KP2A_URL_1 (так его видит автозаполнение KeePass2Android/KeePassDX)
         'win': {'check': {'folder': 'Банки', 'url': 'https://bank.example.com', 'extra': ['KP2A_URL_1', 'https://m.bank.example.com']}}})
    put('bitwarden-encrypted.json', json.dumps({'encrypted': True, 'passwordProtected': True, 'salt': 'c2FsdA==', 'kdfType': 0,
                                                'kdfIterations': 600000, 'data': '2.AAAA|BBBB|CCCC', 'items': []}),
        {'source': 'Bitwarden JSON (зашифрованный)', 'error': True})
    onepux = {'accounts': [{'attrs': {'name': 'Test'}, 'vaults': [{'attrs': {'name': 'Personal'}, 'items': [
        {'state': 'active', 'overview': {'title': 'Example Docs', 'url': 'https://docs.example.com'},
         'details': {'loginFields': [{'designation': 'username', 'value': 'walter'}, {'designation': 'password', 'value': 'Test-Pass-1X1'}],
                     'notesPlain': 'n', 'sections': [{'fields': [{'title': 'one-time password', 'value': {'totp': f'otpauth://totp/D?secret={S3}'}},
                                                               {'title': 'PIN', 'value': {'concealed': '0000'}}]}]}},
        {'state': 'archived', 'overview': {'title': 'old'}, 'details': {}}]}]}]}
    put('1password.1pux', zbytes({'export.attributes': '{"version":3}', 'export.data': json.dumps(onepux)}),
        {'source': '1Password 1PUX', 'count': 1, 'passwords': 1, 'codes': 1, 'check': {'folder': 'Personal', 'extra': ['PIN', '0000']}})
    proton = {'version': '1.21.0', 'userId': 'test', 'encrypted': False, 'vaults': {'share1': {'name': 'Personal', 'description': '', 'items': [
        {'itemId': 'a', 'shareId': 'share1', 'state': 1, 'aliasEmail': None, 'data': {
            'metadata': {'name': 'Example Social', 'note': 'n', 'itemUuid': 'u1'}, 'type': 'login',
            'extraFields': [{'fieldName': 'Резерв', 'type': 'hidden', 'data': {'content': 'backup-code-1'}}],
            'content': {'itemEmail': 'xavier@example.com', 'itemUsername': 'xavier', 'password': 'Test-Pass-PJ1',
                        'urls': ['https://social.example.com', 'https://m.social.example.com'], 'totpUri': f'otpauth://totp/S:x?secret={S1}', 'passkeys': []}}},
        {'itemId': 'b', 'shareId': 'share1', 'state': 2, 'data': {'metadata': {'name': 'В корзине'}, 'type': 'login', 'content': {'password': 'x'}}},
        {'itemId': 'c', 'shareId': 'share1', 'state': 1, 'data': {'metadata': {'name': 'Карта', 'note': ''}, 'type': 'creditCard',
                                                                 'content': {'cardholderName': 'TEST', 'number': '4111111111111111', 'verificationNumber': '321'}}},
        {'itemId': 'd', 'shareId': 'share1', 'state': 1, 'data': {'metadata': {'name': 'Note only', 'note': 'just text'}, 'type': 'note', 'content': {}}}]}}}
    put('proton.zip', zbytes({'Proton Pass/data.json': json.dumps(proton)}),
        {'source': 'Proton Pass ZIP', 'count': 3, 'passwords': 1, 'codes': 1,
         'check': {'username': 'xavier', 'folder': 'Personal', 'extra': ['E-mail', 'xavier@example.com']}})
    put('proton-pgp.zip', zbytes({'Proton Pass/data.pgp': b'-----BEGIN PGP MESSAGE-----\nAAAA\n-----END PGP MESSAGE-----\n'}),
        {'source': 'Proton Pass ZIP (PGP)', 'error': True})
    put('dashlane.zip', zbytes({
        'credentials.csv': csv([['username', 'username2', 'username3', 'title', 'password', 'note', 'url', 'category', 'otpUrl'],
                                ['yvonne', '', '', 'Example Travel', 'Test-Pass-D1', '', 'https://travel.example.com', 'Travel', f'otpauth://totp/T:y?secret={S2}']]),
        'securenotes.csv': csv([['title', 'note'], ['Wi-Fi', 'SSID test-net']]),
        'payments.csv': csv([['type', 'account_name', 'account_holder', 'cc_number', 'code', 'expiration_month', 'expiration_year'],
                             ['payment_card', 'Test card', 'TEST USER', '4111111111111111', '999', '01', '2031']])}),
        {'source': 'Dashlane ZIP (CSV)', 'count': 3, 'passwords': 1, 'codes': 1, 'check': {'username': 'yvonne', 'folder': 'Travel'}})
    put('enpass.json', json.dumps({'folders': [{'uuid': 'fo1', 'title': 'Личное'}], 'items': [
        {'uuid': 'e1', 'title': 'Example Cloud Drive', 'note': 'n', 'folders': ['fo1'], 'trashed': 0, 'archived': 0, 'fields': [
            {'label': 'Username', 'type': 'username', 'value': 'zoe'}, {'label': 'E-mail', 'type': 'email', 'value': 'zoe@example.com'},
            {'label': 'Password', 'type': 'password', 'value': 'Test-Pass-EN1'}, {'label': 'Website', 'type': 'url', 'value': 'https://drive.example.com'},
            {'label': 'TOTP', 'type': 'totp', 'value': S3}, {'label': 'Security question', 'type': 'text', 'value': 'blue'}]}]}),
        {'source': 'Enpass JSON', 'count': 1, 'passwords': 1, 'codes': 1, 'check': {'username': 'zoe', 'folder': 'Личное', 'extra': ['E-mail', 'zoe@example.com']}})
    kx = f'''<?xml version="1.0" encoding="utf-8" standalone="yes"?>
<KeePassFile>
  <Meta><Generator>KeePass</Generator><RecycleBinUUID>cmVjeWNsZWJpbnV1aWQwMQ==</RecycleBinUUID></Meta>
  <Root>
    <Group>
      <UUID>cm9vdGdyb3VwdXVpZDAwMQ==</UUID><Name>Database</Name>
      <Entry>
        <UUID>ZW50cnl1dWlkMDAwMDAwMQ==</UUID>
        <String><Key>Title</Key><Value>Example Router</Value></String>
        <String><Key>UserName</Key><Value>admin</Value></String>
        <String><Key>Password</Key><Value ProtectInMemory="True">Test-Pass-KX1</Value></String>
        <String><Key>URL</Key><Value>http://192.0.2.1/</Value></String>
        <String><Key>Notes</Key><Value>строка 1
строка 2</Value></String>
        <String><Key>TimeOtp-Secret-Base32</Key><Value ProtectInMemory="True">{S1}</Value></String>
        <History><Entry><UUID>ZW50cnl1dWlkMDAwMDAwMQ==</UUID><String><Key>Title</Key><Value>old title</Value></String>
          <String><Key>Password</Key><Value>old-pass</Value></String></Entry></History>
      </Entry>
      <Group>
        <UUID>bWFpbGdyb3VwdXVpZDAwMQ==</UUID><Name>Почта</Name>
        <Entry>
          <UUID>ZW50cnl1dWlkMDAwMDAwMg==</UUID>
          <String><Key>Title</Key><Value>Example Mailbox</Value></String>
          <String><Key>UserName</Key><Value>amy</Value></String>
          <String><Key>Password</Key><Value ProtectInMemory="True">Test-Pass-KX2</Value></String>
          <String><Key>otp</Key><Value>otpauth://totp/M:amy?secret={S2}</Value></String>
          <String><Key>Секретный вопрос</Key><Value>кот</Value></String>
        </Entry>
      </Group>
      <Group>
        <UUID>cmVjeWNsZWJpbnV1aWQwMQ==</UUID><Name>Recycle Bin</Name>
        <Entry><UUID>ZGVsZXRlZGVudHJ5MDAwMQ==</UUID><String><Key>Title</Key><Value>deleted</Value></String>
          <String><Key>Password</Key><Value>deleted-pass</Value></String></Entry>
      </Group>
    </Group>
  </Root>
</KeePassFile>
'''
    put('keepass.xml', kx, {'source': 'KeePass 2 XML', 'count': 2, 'passwords': 2, 'codes': 1,
                            'check': {'title': 'Example Router', 'notes': 'строка 1\nстрока 2', 'extra': ['TimeOtp-Secret-Base32', S1]},
                            'check2': {'title': 'Example Mailbox', 'folder': 'Почта', 'extra': ['Секретный вопрос', 'кот']},
                            # Windows: родные поля кода KeePass (TimeOtp-*) превращаются в ссылку otpauth (поле otp)
                            'win': {'codes': 2, 'check': {'title': 'Example Router', 'notes': 'строка 1\nстрока 2', 'otp_contains': S1}}})
    kpm = '''Websites

Website name: Example Shop
Website URL: https://shop.example.com
Login name: Main account
Login: buyer@example.com
Password: Test-Pass-K1
Comment: first line
second line

---

Applications

Application: Example Messenger
Login name:
Login: user-k2
Password: Test-Pass-K2
Comment:

---

Notes

Name: Wi-Fi at home
Text: SSID test-net

---
'''
    put('kaspersky.txt', kpm, {'source': 'Kaspersky TXT', 'count': 3, 'passwords': 2, 'codes': 0,
                               'check': {'title': 'Example Shop', 'username': 'buyer@example.com', 'notes': 'first line\nsecond line',
                                         'folder': 'Websites', 'extra': ['Имя учётной записи', 'Main account']},
                               'check2': {'title': 'Example Messenger', 'password': 'Test-Pass-K2', 'folder': 'Applications'}})

    # ── коды 2FA ──
    aegis_db = {'version': 3, 'entries': [
        {'type': 'totp', 'uuid': '00000000-0000-0000-0000-00000000000a', 'name': 'alice@example.com', 'issuer': 'Example', 'note': 'n1',
         'favorite': False, 'icon': None, 'info': {'secret': S1, 'algo': 'SHA1', 'digits': 6, 'period': 30}, 'groups': ['g1']},
        {'type': 'hotp', 'uuid': '00000000-0000-0000-0000-00000000000b', 'name': 'bob', 'issuer': 'Example HOTP', 'note': '',
         'icon': None, 'info': {'secret': S2, 'algo': 'SHA256', 'digits': 8, 'counter': 5}, 'groups': []},
        {'type': 'steam', 'uuid': '00000000-0000-0000-0000-00000000000c', 'name': 'player', 'issuer': 'Steam', 'note': '',
         'icon': None, 'info': {'secret': S3, 'algo': 'SHA1', 'digits': 5, 'period': 30}, 'groups': []},
        {'type': 'yandex', 'uuid': '00000000-0000-0000-0000-00000000000d', 'name': 'y', 'issuer': 'Yandex', 'note': '',
         'icon': None, 'info': {'secret': S1, 'algo': 'SHA256', 'digits': 8, 'period': 30, 'pin': '1234'}, 'groups': []}],
        'groups': [{'uuid': 'g1', 'name': 'Работа'}]}
    aegis_expect = {'count': 3, 'passwords': 0, 'codes': 3, 'check': {'title': 'Example', 'username': 'alice@example.com', 'folder': 'Работа',
                                                                      'otp_prefix': 'otpauth://totp/'}}
    put('aegis-plain.json', json.dumps({'version': 1, 'header': {'slots': None, 'params': None}, 'db': aegis_db}, indent=2),
        dict(aegis_expect, source='Aegis (без пароля)'))
    master = rnd(32, 'aegis-master')
    salt = rnd(32, 'aegis-salt')
    n, r, p = 32768, 8, 1
    kek = hashlib.scrypt(PW, salt=salt, n=n, r=r, p=p, dklen=32, maxmem=128 * 1024 * 1024)
    kn = rnd(12, 'aegis-key-nonce')
    kct = AESGCM(kek).encrypt(kn, master, None)
    dn = rnd(12, 'aegis-db-nonce')
    dct = AESGCM(master).encrypt(dn, json.dumps(aegis_db).encode(), None)
    put('aegis-encrypted.json', json.dumps({'version': 1, 'header': {
        'slots': [{'type': 1, 'uuid': '00000000-0000-0000-0000-0000000000ff', 'key': kct[:-16].hex(),
                   'key_params': {'nonce': kn.hex(), 'tag': kct[-16:].hex()}, 'n': n, 'r': r, 'p': p, 'salt': salt.hex(), 'repaired': True}],
        'params': {'nonce': dn.hex(), 'tag': dct[-16:].hex()}}, 'db': base64.b64encode(dct[:-16]).decode()}, indent=2),
        dict(aegis_expect, source='Aegis (с паролем)', password='test-password-123'))
    services = [
        {'name': 'Example Git', 'secret': S1, 'updatedAt': 1700000000000, 'serviceTypeID': None,
         'otp': {'label': 'Example Git:carol', 'account': 'carol', 'issuer': 'Example Git', 'digits': 6, 'period': 30, 'algorithm': 'SHA1',
                 'tokenType': 'TOTP', 'source': 'Link'}, 'order': {'position': 0}, 'icon': {'selected': 'Label'}, 'groupId': 'gr1'},
        {'name': 'Example VPN', 'secret': S2, 'updatedAt': 1700000000000,
         'otp': {'account': 'dave', 'issuer': 'Example VPN', 'digits': 6, 'counter': 3, 'algorithm': 'SHA1', 'tokenType': 'HOTP'},
         'order': {'position': 1}}]
    twofas_expect = {'count': 2, 'passwords': 0, 'codes': 2, 'check': {'title': 'Example Git', 'username': 'carol', 'folder': 'Личное'}}
    put('2fas-plain.2fas', json.dumps({'services': services, 'groups': [{'id': 'gr1', 'name': 'Личное', 'isExpanded': True}],
                                       'updatedAt': 1700000000000, 'schemaVersion': 4, 'appVersionCode': 5000000, 'appOrigin': 'android'}),
        dict(twofas_expect, source='2FAS (без пароля)'))
    salt2 = rnd(256, '2fas-salt')
    key2 = hashlib.pbkdf2_hmac('sha256', PW, salt2, 10000, 32)
    iv2 = rnd(12, '2fas-iv')
    ct2 = AESGCM(key2).encrypt(iv2, json.dumps(services).encode(), None)
    ivr = rnd(12, '2fas-ref-iv')
    ref = AESGCM(key2).encrypt(ivr, b'tRViSsLKzd86Hprh4ceC2OP7xazn4rrt4xhfEUbOjxLX8Rc3mkISXE0lWbmnWfggogbBJhtYgpK6fMl1D6mtsy92R3HkdGfwuXbzLebqVFJsR7IZ2w58t938iymwG4824igYy1wi6n2WDpO1Q1P69zwJGs2F5a1qP4MyIiDSD7NCV2OvidXQCBnDlGfmz0f1BQySRkkt4ryiJeCjD2o4QsveJ9uDBUn8ELyOrESv5R5DMDkD4iAF8TXU7KyoJujd', None)
    put('2fas-encrypted.2fas', json.dumps({'services': [], 'groups': [{'id': 'gr1', 'name': 'Личное', 'isExpanded': True}],
                                           'updatedAt': 1700000000000, 'schemaVersion': 4, 'appVersionCode': 5000000, 'appOrigin': 'android',
                                           'servicesEncrypted': ':'.join(base64.b64encode(x).decode() for x in (ct2, salt2, iv2)),
                                           'reference': ':'.join(base64.b64encode(x).decode() for x in (ref, salt2, ivr))}),
        dict(twofas_expect, source='2FAS (с паролем)', password='test-password-123'))
    put('lastpass-authenticator.json', json.dumps({'version': 3, 'deviceId': '', 'deviceSecret': '', 'localDeviceId': 'x', 'folders': [
        {'id': 0, 'name': 'Favorites', 'isOpened': True}, {'id': 1, 'name': 'Other Accounts', 'isOpened': True}], 'accounts': [
        {'accountID': 'a1', 'issuerName': 'Example Login', 'originalIssuerName': 'Example Login', 'userName': 'erin', 'originalUserName': 'erin',
         'pushNotification': False, 'secret': S3, 'timeStep': 30, 'digits': 6, 'creationTimestamp': 1700000000000, 'isFavorite': False,
         'algorithm': 'SHA1', 'folderData': {'folderId': 1, 'position': 0}}]}),
        {'source': 'LastPass Authenticator', 'count': 1, 'passwords': 0, 'codes': 1, 'check': {'title': 'Example Login', 'username': 'erin'}})
    put('bitwarden-authenticator.json', json.dumps({'encrypted': False, 'items': [
        {'id': 'b1', 'name': 'Example Admin', 'folderId': None, 'organizationId': None, 'collectionIds': None, 'notes': None, 'type': 1,
         'login': {'totp': f'otpauth://totp/Example%20Admin:frank?secret={S1}&issuer=Example%20Admin', 'uris': None, 'username': 'frank'},
         'favorite': False}]}),
        {'source': 'Bitwarden Authenticator', 'count': 1, 'passwords': 0, 'codes': 1, 'check': {'username': 'frank'}})
    put('ente-auth.txt', f'otpauth://totp/Example%20One:gina?secret={S1}&issuer=Example%20One&algorithm=SHA1&digits=6&period=30\n'
                         f'otpauth://totp/Example%20Two:hank?secret={S2}&issuer=Example%20Two\n'
                         f'otpauth://hotp/Example%20Three?secret={S3}&issuer=Example%20Three&counter=7\n',
        {'source': 'Ente Auth (текст)', 'count': 3, 'passwords': 0, 'codes': 3, 'check': {'title': 'Example One', 'username': 'gina'}})
    put('proton-authenticator.json', json.dumps({'version': 1, 'entries': [
        {'id': 'p1', 'content': {'id': 'p1', 'uri': f'otpauth://totp/Example%20Proton:iris?secret={S2}&issuer=Example%20Proton',
                                 'entry_type': 'Totp', 'name': 'Example Proton'}, 'note': None}]}),
        {'source': 'Proton Authenticator', 'count': 1, 'passwords': 0, 'codes': 1, 'check': {'title': 'Example Proton', 'username': 'iris'}})
    put('andotp.json', json.dumps([{'secret': S1, 'issuer': 'Example AndOTP', 'label': 'jack', 'digits': 6, 'type': 'TOTP', 'algorithm': 'SHA1',
                                    'thumbnail': 'Default', 'last_used': 0, 'used_frequency': 0, 'period': 30, 'tags': []}]),
        {'source': 'andOTP', 'count': 1, 'passwords': 0, 'codes': 1, 'check': {'title': 'Example AndOTP', 'username': 'jack'}})
    sec = list(struct.unpack('10b', base64.b32decode(S1)))
    put('freeotp-plus.json', json.dumps({'tokenOrder': ['Example FreeOTP:kate'], 'tokens': [
        {'algo': 'SHA1', 'counter': 0, 'digits': 6, 'issuerExt': 'Example FreeOTP', 'label': 'kate', 'period': 30, 'secret': sec, 'type': 'TOTP'}]}),
        {'source': 'FreeOTP+', 'count': 1, 'passwords': 0, 'codes': 1, 'check': {'title': 'Example FreeOTP', 'otp_contains': S1}})

    def pb_var(v):
        out = b''
        while True:
            b = v & 0x7F; v >>= 7
            out += bytes([b | (0x80 if v else 0)])
            if not v:
                return out

    def pb_bytes(field, data):
        return pb_var((field << 3) | 2) + pb_var(len(data)) + data

    def pb_num(field, v):
        return pb_var(field << 3) + pb_var(v)

    def otp_param(secret, name, issuer):
        return pb_bytes(1, base64.b32decode(secret)) + pb_bytes(2, name.encode()) + pb_bytes(3, issuer.encode()) + \
            pb_num(4, 1) + pb_num(5, 1) + pb_num(6, 2)
    payload = pb_bytes(1, otp_param(S1, 'Example GA:liam', 'Example GA')) + pb_bytes(1, otp_param(S2, 'mia', 'Example GA2')) + \
        pb_num(2, 1) + pb_num(3, 1) + pb_num(4, 0) + pb_num(5, 42)
    from urllib.parse import quote
    put('google-authenticator-migration.txt', 'otpauth-migration://offline?data=' + quote(base64.b64encode(payload).decode(), safe='') + '\n',
        {'source': 'Google Authenticator (ссылка из QR переноса)', 'count': 2, 'passwords': 0, 'codes': 2, 'check': {'title': 'Example GA'}})

    # ── прямой перенос: CXF (то же, что отдаёт другой менеджер по FIDO CXP) ──
    pk = ec.derive_private_key(int.from_bytes(rnd(32, 'passkey'), 'big') % (2 ** 255) + 1, ec.SECP256R1())
    der = pk.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    b64u = lambda b: base64.urlsafe_b64encode(b).decode().rstrip('=')
    cxf = {'version': {'major': 1, 'minor': 0}, 'exporterRpId': 'exporter.example.com', 'exporterDisplayName': 'Example Exporter',
           'timestamp': 1765500000, 'accounts': [{'id': b64u(b'acct'), 'username': '', 'email': 'user@example.com', 'collections': [
               {'id': b64u(b'col1'), 'title': 'Работа', 'items': [{'item': b64u(b'item1'), 'account': b64u(b'acct')}]}], 'items': [
               {'id': b64u(b'item1'), 'creationAt': 1700000000, 'modifiedAt': 1700000000, 'title': 'Example Work', 'scope': {'urls': ['https://work.example.com']},
                'credentials': [
                    {'type': 'basic-auth', 'username': {'fieldType': 'string', 'value': 'nora'}, 'password': {'fieldType': 'concealed-string', 'value': 'Test-Pass-CXF1'}},
                    {'type': 'totp', 'secret': S1, 'period': 30, 'digits': 6, 'username': 'nora', 'algorithm': 'sha1', 'issuer': 'Example Work'},
                    {'type': 'note', 'content': {'fieldType': 'string', 'value': 'cxf note'}}]},
               {'id': b64u(b'item2'), 'title': 'Example Passkey Site', 'scope': {'urls': ['https://passkey.example.com']},
                'credentials': [{'type': 'passkey', 'credentialId': b64u(rnd(16, 'credid')), 'rpId': 'passkey.example.com', 'username': 'oscar',
                                 'userDisplayName': 'Oscar', 'userHandle': b64u(rnd(16, 'uh')), 'key': b64u(der)}]}]}]}
    put('cxf.json', json.dumps(cxf, ensure_ascii=False, indent=2),
        {'source': 'CXF (FIDO Credential Exchange)', 'count': 2, 'passwords': 1, 'codes': 1, 'passkeys': 1,
         'check': {'title': 'Example Work', 'username': 'nora', 'password': 'Test-Pass-CXF1', 'folder': 'Работа', 'notes': 'cxf note'},
         'check2': {'title': 'Example Passkey Site', 'passkey_rp': 'passkey.example.com'}})

    with open(os.path.join(OUT, 'MANIFEST.json'), 'w', encoding='utf-8') as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1, sort_keys=True)
    print(len(manifest), 'файлов в', os.path.abspath(OUT))


if __name__ == '__main__':
    main()
