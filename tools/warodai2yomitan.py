#!/usr/bin/env python3
"""
warodai2yomitan.py — convert WARODAI (warodai.txt) into a Yomitan dictionary (.zip)
formatted in the spirit of Jitendex:

  * numbered senses, register/field labels as coloured "pills" with tooltips;
  * every example sits in its own framed box, the headword (incl. "～") is highlighted,
    kanji readings "/ヨミ/" are shown as furigana;
  * idioms (◇) get a differently coloured frame;
  * cross references ("см.", "ср.", "тж." …) are clickable, and the referenced article is
    quoted inline (open for pure "see X" articles/senses, collapsible otherwise);
  * set phrases / examples become separate Yomitan entries (with a link back to the article),
    with guessed readings and verb/adjective rules so that Yomitan can deinflect them.

Usage:
    python warodai2yomitan.py warodai.txt -o warodai_yomitan.zip
    python warodai2yomitan.py --help
"""
import argparse
import collections
import datetime
import gzip
import json
import re
import sys
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile

# --------------------------------------------------------------------------- characters

def is_kanji(c):
    o = ord(c)
    return (0x4E00 <= o <= 0x9FFF or 0x3400 <= o <= 0x4DBF or 0xF900 <= o <= 0xFAFF
            or 0x20000 <= o <= 0x2FFFF or c in '々〆〇ヶ')


def is_hira(c):
    return '\u3041' <= c <= '\u309f'


def is_kata(c):
    return '\u30a0' <= c <= '\u30ff'


def is_kana(c):
    return is_hira(c) or is_kata(c)


def is_jp_core(c):
    return is_kanji(c) or is_kana(c) or c == '～'


def kata2hira(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)


CYR = re.compile('[А-Яа-яЁё]')
ROMAN_TAIL = re.compile(r'[IVX]+$')
PARTICLES = set('をがにはへでともの')
# readings for very frequent single kanji in example sentences
SINGLE_KANJI = {"彼": "かれ", "私": "わたし", "僕": "ぼく", "君": "きみ", "俺": "おれ", "家": "いえ",
                "雨": "あめ", "水": "みず", "目": "め", "手": "て", "足": "あし",
                "顔": "かお", "金": "かね", "首": "くび", "胸": "むね", "腹": "はら", "頭": "あたま",
                "口": "くち", "耳": "みみ", "鼻": "はな", "心": "こころ", "道": "みち", "話": "はなし",
                
                "外": "そと", "山": "やま",
                "川": "かわ", "花": "はな", "空": "そら", "海": "うみ", "声": "こえ",
                "息": "いき", "血": "ち", "肩": "かた", "腕": "うで", "指": "ゆび", "背": "せ", }

# --------------------------------------------------------------------------- styles

S_PILL_BASE = {"fontSize": "0.75em", "fontWeight": "bold", "padding": "0.1em 0.35em",
               "borderRadius": "0.3em", "color": "white", "marginRight": "0.25em",
               "verticalAlign": "text-bottom", "cursor": "help", "wordBreak": "keep-all",
               "fontStyle": "normal"}
PILL_COLORS = {"reg": "#565656", "field": "#7a4fa3", "lang": "#2e7d6b", "gram": "#b5651d",
               "geo": "#3b6ea8"}
S_NOTE = {"fontStyle": "italic", "color": "#8c8c8c"}
S_EX_BOX = {"borderStyle": "none none none solid", "borderWidth": "0 0 0 3px",
            "borderColor": "rgba(127,127,127,0.6)", "backgroundColor": "rgba(127,127,127,0.09)",
            "borderRadius": "0.3em", "padding": "0.15em 0.5em", "marginTop": "0.2em",
            "marginBottom": "0.2em"}
S_IDIOM_BOX = dict(S_EX_BOX, borderColor="rgba(230,140,30,0.85)",
                   backgroundColor="rgba(230,140,30,0.09)")
S_REF_BOX = {"borderStyle": "solid", "borderWidth": "1px", "borderColor": "rgba(60,130,220,0.55)",
             "borderRadius": "0.3em", "padding": "0.15em 0.5em", "marginTop": "0.25em",
             "marginBottom": "0.25em", "backgroundColor": "rgba(60,130,220,0.06)"}
S_EX_JA = {"fontSize": "1.05em"}
S_EX_RU = {}
S_KEY = {"color": "#e0663a", "fontWeight": "bold"}
S_SENSE_NUM = {"fontWeight": "bold", "marginRight": "0.3em"}
S_SMALL = {"fontSize": "0.85em", "color": "#8c8c8c"}

# --------------------------------------------------------------------------- abbreviations

ABBR = {
    # register / style
    "кн.": ("reg", "книжный стиль"), "разг.": ("reg", "разговорное"), "прост.": ("reg", "просторечие"),
    "уст.": ("reg", "устаревшее"), "поэт.": ("reg", "поэтическое"), "вежл.": ("reg", "вежливое"),
    "эпист.": ("reg", "эпистолярный стиль"), "обр.": ("reg", "образное выражение"),
    "перен.": ("reg", "переносное значение"), "прям.": ("reg", "прямое значение"),
    "погов.": ("reg", "поговорка"), "посл.": ("reg", "пословица"), "диал.": ("reg", "диалектное"),
    "пров.": ("reg", "провинциализм"), "жарг.": ("reg", "жаргон"), "сл.": ("reg", "сленг"),
    "дет.": ("reg", "детская речь"), "презр.": ("reg", "презрительно"), "вульг.": ("reg", "вульгарно"),
    "ирон.": ("reg", "иронически"), "бран.": ("reg", "бранное"), "пренебр.": ("reg", "пренебрежительно"),
    "неодобр.": ("reg", "неодобрительно"), "груб.": ("reg", "грубое"), "ласк.": ("reg", "ласкательно"),
    "шутл.": ("reg", "шутливо"), "женск.": ("reg", "женская речь"), "студ.": ("reg", "студенческое"),
    "совр.": ("reg", "современное"), "бывш.": ("reg", "бывший"), "неправ.": ("reg", "неправильно"),
    "искаж.": ("reg", "искажённое"), "ономат.": ("reg", "ономатопея"), "редко": ("reg", "редко"),
    "ант.": ("reg", "антоним"), "противоп.": ("reg", "противоположное"),
    # grammar
    "связ.": ("gram", "в связанном употреблении (в сочетаниях)"), "сущ.": ("gram", "существительное"),
    "гл.": ("gram", "глагол"), "прил.": ("gram", "прилагательное"), "нареч.": ("gram", "наречие"),
    "межд.": ("gram", "междометие"), "числ.": ("gram", "числительное"), "числит.": ("gram", "числительное"),
    "мест.": ("gram", "местоимение"), "преф.": ("gram", "префикс"), "суф.": ("gram", "суффикс"),
    "сложн.": ("gram", "в сложных словах"), "синт.": ("gram", "синтаксическое"), "сокр.": ("gram", "сокращение"),
    "отриц.": ("gram", "отрицательная форма"), "опред.": ("gram", "определение"),
    "сказ.": ("gram", "сказуемое"), "деепр.": ("gram", "деепричастие"), "перех.": ("gram", "переходный"),
    "неперех.": ("gram", "непереходный"), "страд.": ("gram", "страдательный залог"),
    "побуд.": ("gram", "побудительный"), "повел.": ("gram", "повелительное"), "грам.": ("gram", "грамматика"),
    "предл.": ("gram", "предложный"), "постпоз.": ("gram", "в постпозиции"), "постпозиц.": ("gram", "в постпозиции"),
    "усил.": ("gram", "усилительное"), "вопр.": ("gram", "вопросительное"), "указ.": ("gram", "указательное"),
    "мн.": ("gram", "множественное число"), "ч.": ("gram", "число"), "знач.": ("gram", "значение"),
    "сочет.": ("gram", "сочетание"), "форма": ("gram", "форма"), "накл.": ("gram", "наклонение"),
    # origin languages
    "англ.": ("lang", "английский"), "фр.": ("lang", "французский"), "нем.": ("lang", "немецкий"),
    "голл.": ("lang", "голландский"), "португ.": ("lang", "португальский"), "кит.": ("lang", "китайский"),
    "санскр.": ("lang", "санскрит"), "лат.": ("lang", "латинский"), "ит.": ("lang", "итальянский"),
    "исп.": ("lang", "испанский"), "русск.": ("lang", "русский"), "амер.": ("lang", "американизм"),
    "греч.": ("lang", "греческий"), "кор.": ("lang", "корейский"), "малайск.": ("lang", "малайский"),
    "яп.": ("lang", "японский"), "перс.": ("lang", "персидский"), "франц.": ("lang", "французский"),
    "гол.": ("lang", "голландский"), "европ.": ("lang", "европейский"),
    # fields
    "бот.": ("field", "ботаника"), "мед.": ("field", "медицина"), "воен.": ("field", "военное дело"),
    "спорт.": ("field", "спорт"), "юр.": ("field", "юриспруденция"), "тех.": ("field", "техника"),
    "мор.": ("field", "морское дело"), "эл.": ("field", "электротехника"), "мин.": ("field", "минералогия"),
    "физ.": ("field", "физика"), "бирж.": ("field", "биржевое"), "геол.": ("field", "геология"),
    "муз.": ("field", "музыка"), "мат.": ("field", "математика"), "ком.": ("field", "коммерция"),
    "хим.": ("field", "химия"), "театр.": ("field", "театр"), "эк.": ("field", "экономика"),
    "астр.": ("field", "астрономия"), "анат.": ("field", "анатомия"), "филос.": ("field", "философия"),
    "ав.": ("field", "авиация"), "орнит.": ("field", "орнитология"), "биол.": ("field", "биология"),
    "лит.": ("field", "литература"), "зоол.": ("field", "зоология"), "ихт.": ("field", "ихтиология"),
    "стр.": ("field", "строительство"), "полигр.": ("field", "полиграфия"), "фин.": ("field", "финансы"),
    "полит.": ("field", "политика"), "энт.": ("field", "энтомология"), "лог.": ("field", "логика"),
    "горн.": ("field", "горное дело"), "геом.": ("field", "геометрия"), "фарм.": ("field", "фармакология"),
    "физиол.": ("field", "физиология"), "бухг.": ("field", "бухгалтерия"), "архит.": ("field", "архитектура"),
    "метеор.": ("field", "метеорология"), "иск.": ("field", "искусство"), "шахм.": ("field", "шахматы"),
    "психол.": ("field", "психология"), "лингв.": ("field", "лингвистика"), "рел.": ("field", "религия"),
    "жив.": ("field", "живопись"), "топ.": ("field", "топография"), "метал.": ("field", "металлургия"),
    "вет.": ("field", "ветеринария"), "археол.": ("field", "археология"), "опт.": ("field", "оптика"),
    "телев.": ("field", "телевидение"), "дип.": ("field", "дипломатия"), "миф.": ("field", "мифология"),
    "мех.": ("field", "механика"), "геод.": ("field", "геодезия"), "авт.": ("field", "автодело"),
    "тип.": ("field", "типографское дело"), "инф.": ("field", "информатика"), "биохим.": ("field", "биохимия"),
    "карт.": ("field", "карточная игра"), "текст.": ("field", "текстильное дело"), "кул.": ("field", "кулинария"),
    "антр.": ("field", "антропология"), "палеонт.": ("field", "палеонтология"), "арт.": ("field", "артиллерия"),
    "ист.": ("field", "история"), "буд.": ("field", "буддизм"), "фото": ("field", "фотография"),
    "геогр.": ("geo", "география"), "фил.": ("field", "филология"), "филол.": ("field", "филология"),
    "этн.": ("field", "этнография"), "гидр.": ("field", "гидрология"), "телевид.": ("field", "телевидение"),
    "сем.": ("field", "семантика"), "синт": ("gram", "синтаксис"),
}
# words that should stay plain italic text even though they are abbreviations
NON_PILL = {"см.", "ср.", "тж.", "букв.", "напр.", "т.", "п.", "д.", "и", "др.", "л.", "тк.", "г.", "гг.",
            "вм.", "о", "от", "в", "к"}

# --------------------------------------------------------------------------- JMdict

JMDICT_V5 = {"v5u", "v5u-s", "v5k", "v5k-s", "v5g", "v5s", "v5t", "v5n", "v5b", "v5m", "v5r", "v5r-i", "v5aru"}
JMDICT_V1 = {"v1", "v1-s"}
JMDICT_VS = {"vs", "vs-s", "vs-i"}
JMDICT_ADJ_I = {"adj-i", "adj-ix"}

JMDICT_PILLS = [
    # Части речи и спряжения (gram)
    ({"n"}, "сущ.", "существительное", "gram"),
    ({"n-suf"}, "суф.сущ.", "суффиксальное существительное", "gram"),
    ({"n-pref"}, "преф.сущ.", "префиксальное существительное", "gram"),
    (JMDICT_V5, "годан", "глагол 1-го спряжения (годан)", "gram"),
    (JMDICT_V1, "итидан", "глагол 2-го спряжения (итидан)", "gram"),
    ({"vk"}, "ка-хэн", "неправильный глагол 来る", "gram"),
    ({"vz"}, "дзуру", "глагол на -ずる", "gram"),
    (JMDICT_VS, "する", "глагол с する", "gram"),
    ({"vs-c"}, "су-кл.", "классический глагол с す", "gram"),
    ({"vt"}, "перех.", "переходный глагол", "gram"),
    ({"vi"}, "неперех.", "непереходный глагол", "gram"),
    (JMDICT_ADJ_I, "い-прил.", "предикативное прилагательное на い", "gram"),
    ({"adj-na"}, "な-прил.", "полупредикативное прилагательное на な", "gram"),
    ({"adj-no"}, "の-опр.", "определение с частицей の", "gram"),
    ({"adj-t"}, "たる-прил.", "книжное прилагательное на たる", "gram"),
    ({"adj-f"}, "опред.", "преноминативное определение", "gram"),
    ({"adj-pn"}, "приимен.", "приименное слово (рэнтайси)", "gram"),
    ({"adv"}, "нареч.", "наречие", "gram"),
    ({"adv-to"}, "と-нареч.", "наречие с частицей と", "gram"),
    ({"exp"}, "выраж.", "устойчивое выражение / оборот", "gram"),
    ({"pn"}, "мест.", "местоимение", "gram"),
    ({"num"}, "числ.", "числительное", "gram"),
    ({"ctr"}, "счётн.", "счётное слово", "gram"),
    ({"prt"}, "част.", "частица", "gram"),
    ({"conj"}, "союз", "союз", "gram"),
    ({"int"}, "межд.", "междометие", "gram"),
    ({"pref"}, "преф.", "префикс", "gram"),
    ({"suf"}, "суф.", "суффикс", "gram"),
    ({"aux", "aux-v", "aux-adj"}, "вспом.", "вспомогательное слово / глагол / прил.", "gram"),
    ({"cop"}, "связка", "глагол-связка", "gram"),
    ({"v4r", "v4k", "v4s", "v4h", "v4t", "v4b", "v4m", "v4g",
      "v2r-s", "v2m-s", "v2k-s", "v2h-s", "v2y-s", "v2a-s", "v2t-k", "v2y-k",
      "v2t-s", "v2b-k", "v2s-s", "v2n-s", "v2h-k", "v2r-k", "v2g-s", "v2d-s",
      "v2k-k", "v2g-k", "v2z-s", "v2w-s", "vr", "vn", "adj-ku", "adj-shiku", "adj-nari"},
     "кл.грам.", "классическая / архаичная грамматическая форма", "gram"),
    # Стиль, регистр и особенности (reg)
    ({"uk"}, "кана", "обычно записывается каной", "reg"),
    ({"col"}, "разг.", "разговорное", "reg"),
    ({"sl"}, "сл.", "сленг", "reg"),
    ({"net-sl"}, "инет-сл.", "интернет-сленг", "reg"),
    ({"m-sl"}, "манга-сл.", "сленг манги", "reg"),
    ({"on-mim"}, "ономат.", "ономатопея / звукоподражание", "reg"),
    ({"yoji"}, "ёдзи", "ёдзидзюкуго (4-иероглифная идиома)", "reg"),
    ({"id"}, "идиома", "идиоматическое выражение", "reg"),
    ({"proverb"}, "посл.", "пословица", "reg"),
    ({"hon"}, "вежл.", "почтительное (сонкэйго)", "reg"),
    ({"hum"}, "скр.", "скромное (кэндзёго)", "reg"),
    ({"pol"}, "учт.", "учтивое (тэйнейго)", "reg"),
    ({"form"}, "офиц.", "официальный / книжный стиль", "reg"),
    ({"poet"}, "поэт.", "поэтическое", "reg"),
    ({"arch"}, "арх.", "архаизм", "reg"),
    ({"obs"}, "уст.", "устаревшее", "reg"),
    ({"dated"}, "устар.", "устаревающее", "reg"),
    ({"rare"}, "редк.", "редкое", "reg"),
    ({"hist"}, "ист.", "исторический термин", "field"),
    ({"abbr"}, "сокр.", "сокращение", "reg"),
    ({"joc"}, "шутл.", "шутливое", "reg"),
    ({"fam"}, "фам.", "фамильярное", "reg"),
    ({"chn"}, "дет.", "детская речь", "reg"),
    ({"fem"}, "жен.", "женская речь", "reg"),
    ({"male"}, "муж.", "мужская речь", "reg"),
    ({"derog"}, "пренебр.", "пренебрежительное / оскорбительное", "reg"),
    ({"vulg"}, "вульг.", "вульгарное", "reg"),
    ({"euph"}, "эвф.", "эвфемизм", "reg"),
    ({"sens"}, "чувств.", "деликатная / табуированная лексика", "reg"),
    # Области знаний и тематика (field)
    ({"comp"}, "информ.", "информатика / компьютеры", "field"),
    ({"internet"}, "инет", "интернет", "field"),
    ({"med"}, "мед.", "медицина", "field"),
    ({"anat"}, "анат.", "анатомия", "field"),
    ({"physiol"}, "физиол.", "физиология", "field"),
    ({"pharm"}, "фарм.", "фармакология", "field"),
    ({"pathol"}, "патол.", "патология", "field"),
    ({"surg"}, "хирург.", "хирургия", "field"),
    ({"dent"}, "стомат.", "стоматология", "field"),
    ({"vet"}, "вет.", "ветеринария", "field"),
    ({"psy", "psych"}, "психол.", "психология / психиатрия", "field"),
    ({"psyanal"}, "психоан.", "психоанализ", "field"),
    ({"food"}, "кул.", "еда / кулинария", "field"),
    ({"Buddh"}, "будд.", "буддизм", "field"),
    ({"Shinto"}, "синт.", "синтоизм", "field"),
    ({"Christn"}, "христ.", "христианство", "field"),
    ({"math"}, "мат.", "математика", "field"),
    ({"geom"}, "геом.", "геометрия", "field"),
    ({"stat"}, "стат.", "статистика", "field"),
    ({"chem"}, "хим.", "химия", "field"),
    ({"biochem"}, "биохим.", "биохимия", "field"),
    ({"physics"}, "физ.", "физика", "field"),
    ({"astron"}, "астр.", "астрономия", "field"),
    ({"law"}, "юр.", "право / юриспруденция", "field"),
    ({"politics"}, "полит.", "политика", "field"),
    ({"econ"}, "эк.", "экономика", "field"),
    ({"finc"}, "фин.", "финансы", "field"),
    ({"bus"}, "бизн.", "бизнес", "field"),
    ({"stockm"}, "бирж.", "биржа / фондовый рынок", "field"),
    ({"tradem"}, "торг.марка", "торговая марка", "field"),
    ({"ling"}, "лингв.", "лингвистика", "field"),
    ({"gramm"}, "грам.", "грамматика", "field"),
    ({"music"}, "муз.", "музыка", "field"),
    ({"art"}, "иск.", "искусство", "field"),
    ({"photo"}, "фото", "фотография", "field"),
    ({"film"}, "кино", "кинематограф", "field"),
    ({"tv"}, "ТВ", "телевидение", "field"),
    ({"audvid"}, "аудио/видео", "аудио и видео", "field"),
    ({"manga"}, "манга", "манга", "field"),
    ({"vidg"}, "видеоигры", "видеоигры", "field"),
    ({"kabuki"}, "кабуки", "театр кабуки", "field"),
    ({"noh"}, "но", "театр но", "field"),
    ({"sports"}, "спорт", "спорт", "field"),
    ({"baseb"}, "бейсбол", "бейсбол", "field"),
    ({"sumo"}, "сумо", "сумо", "field"),
    ({"golf"}, "гольф", "гольф", "field"),
    ({"boxing"}, "бокс", "бокс", "field"),
    ({"prowres"}, "рестлинг", "профессиональный рестлинг", "field"),
    ({"ski"}, "лыжи", "лыжный спорт", "field"),
    ({"figskt"}, "фиг.кат.", "фигурное катание", "field"),
    ({"horse"}, "кон.спорт", "конный спорт / скачки", "field"),
    ({"MA"}, "боев.иск.", "боевые искусства", "field"),
    ({"mahj"}, "маджонг", "маджонг", "field"),
    ({"go"}, "го", "игра го", "field"),
    ({"shogi"}, "сёги", "сёги", "field"),
    ({"hanaf"}, "ханафуда", "карточная игра ханафуда", "field"),
    ({"cards"}, "карты", "карточные игры", "field"),
    ({"biol"}, "биол.", "биология", "field"),
    ({"bot"}, "бот.", "ботаника", "field"),
    ({"zool"}, "зоол.", "зоология", "field"),
    ({"ornith"}, "орнит.", "орнитология", "field"),
    ({"ent"}, "энт.", "энтомология", "field"),
    ({"fish"}, "рыб.", "рыболовство / ихтиология", "field"),
    ({"genet"}, "генет.", "генетика", "field"),
    ({"embryo"}, "эмбр.", "эмбриология", "field"),
    ({"ecol"}, "экол.", "экология", "field"),
    ({"geol"}, "геол.", "геология", "field"),
    ({"geogr"}, "геогр.", "география", "field"),
    ({"min"}, "мин.", "минералогия", "field"),
    ({"cryst"}, "крист.", "кристаллография", "field"),
    ({"paleo"}, "палеонт.", "палеонтология", "field"),
    ({"archeol"}, "археол.", "археология", "field"),
    ({"mil"}, "воен.", "военное дело", "field"),
    ({"phil"}, "филос.", "философия", "field"),
    ({"logic"}, "лог.", "логика", "field"),
    ({"print"}, "полигр.", "полиграфия", "field"),
    ({"archit"}, "архит.", "архитектура", "field"),
    ({"civeng"}, "гражд.стр.", "гражданское строительство", "field"),
    ({"elec"}, "электр.", "электричество", "field"),
    ({"electr"}, "электрон.", "электроника", "field"),
    ({"telec"}, "телеком.", "телекоммуникации", "field"),
    ({"engr"}, "инж.", "инженерия", "field"),
    ({"mech"}, "мех.", "механика", "field"),
    ({"met"}, "метео.", "метеорология", "field"),
    ({"mining"}, "горн.", "горное дело", "field"),
    ({"motor"}, "авто", "автомобили", "field"),
    ({"aviat"}, "авиа", "авиация", "field"),
    ({"rail"}, "ж/д", "железные дороги", "field"),
    ({"agric"}, "с/х", "сельское хозяйство", "field"),
    ({"gardn"}, "садов.", "садоводство", "field"),
    ({"cloth"}, "одежда", "одежда / текстиль", "field"),
    ({"grmyth"}, "греч.миф.", "греческая мифология", "field"),
    ({"rommyth"}, "рим.миф.", "римская мифология", "field"),
    ({"jpmyth"}, "яп.миф.", "японская мифология", "field"),
    ({"chmyth"}, "кит.миф.", "китайская мифология", "field"),
]


def _open_jmdict(path):
    return gzip.open(path, 'rb') if path.endswith('.gz') else open(path, 'rb')


def load_jmdict(path):
    """Parse JMdict XML (.gz or .xml) and build lookup indices."""
    with _open_jmdict(path) as f:
        head = []
        for _ in range(800):
            line = f.readline().decode('utf-8', errors='replace')
            head.append(line)
            if '<entry>' in line:
                break
    ents = dict(re.findall(r'<!ENTITY\s+([\w-]+)\s+"([^"]+)">', ''.join(head)))
    rev = {v: k for k, v in ents.items()}

    entries = {}
    by_pair = collections.defaultdict(list)
    by_kana = collections.defaultdict(list)

    with _open_jmdict(path) as f:
        for _, el in ET.iterparse(f, events=('end',)):
            if el.tag != 'entry':
                continue
            seq = int(el.findtext('ent_seq'))
            ks = [k.findtext('keb') for k in el.findall('k_ele') if k.findtext('keb')]
            rs = []
            for r in el.findall('r_ele'):
                reb = r.findtext('reb')
                if not reb:
                    continue
                restr = {x.text for x in r.findall('re_restr') if x.text}
                nokanji = r.find('re_nokanji') is not None
                rs.append((reb, restr, nokanji))

            senses = []
            all_pos = []
            all_misc = []
            all_field = []
            for s in el.findall('sense'):
                pos = [rev.get(p.text, p.text) for p in s.findall('pos') if p.text]
                misc = [rev.get(m.text, m.text) for m in s.findall('misc') if m.text]
                field = [rev.get(x.text, x.text) for x in s.findall('field') if x.text]
                gl = [g.text for g in s.findall('gloss') if g.text]
                all_pos.extend(pos)
                all_misc.extend(misc)
                all_field.extend(field)
                if gl:
                    senses.append({"pos": pos, "misc": misc, "field": field, "g": gl})

            pairs = []
            if ks:
                for reb, restr, nokanji in rs:
                    if nokanji:
                        pairs.append((reb, reb))
                    elif restr:
                        for keb in ks:
                            if keb in restr:
                                pairs.append((keb, reb))
                    else:
                        for keb in ks:
                            pairs.append((keb, reb))
                if 'uk' in all_misc:
                    for reb, _, _ in rs:
                        pairs.append((reb, reb))
            else:
                for reb, _, _ in rs:
                    pairs.append((reb, reb))

            # deduplicate pairs preserving order
            seen_p = set()
            uniq_pairs = []
            for p in pairs:
                if p not in seen_p:
                    seen_p.add(p)
                    uniq_pairs.append(p)

            pos_set = list(dict.fromkeys(all_pos))
            misc_set = list(dict.fromkeys(all_misc))
            field_set = list(dict.fromkeys(all_field))
            obj = {
                "id": seq,
                "k": ks,
                "r": [r[0] for r in rs],
                "pos": pos_set,
                "misc": misc_set,
                "field": field_set,
                "senses": senses,
                "pairs": uniq_pairs,
            }
            entries[seq] = obj
            for t, rd in uniq_pairs:
                by_pair[(t, rd)].append(seq)
                by_pair[(t, kata2hira(rd))].append(seq)
                if t == rd:
                    by_kana[rd].append(seq)
            el.clear()

    return {"entries": entries, "by_pair": by_pair, "by_kana": by_kana}


def jmdict_rules(pos_list):
    ps = set(pos_list)
    r = []
    if ps & JMDICT_V5:
        r.append("v5")
    if ps & JMDICT_V1:
        r.append("v1")
    if ps & JMDICT_VS:
        r.append("vs")
    if "vk" in ps:
        r.append("vk")
    if "vz" in ps:
        r.append("vz")
    if ps & JMDICT_ADJ_I:
        r.append("adj-i")
    return " ".join(r)


def jmdict_pills(pos_list, misc_list):
    tags = set(pos_list) | set(misc_list)
    pills = []
    for codes, label, title, ckey in JMDICT_PILLS:
        if tags & codes:
            pills.append({
                "tag": "span",
                "title": title,
                "data": {"code": label},
                "style": dict(S_PILL_BASE, backgroundColor=PILL_COLORS[ckey]),
                "content": label,
            })
    return pills


# --------------------------------------------------------------------------- data model


class Entry:
    __slots__ = ("id", "kana", "kanji", "num", "rom", "extra", "lines", "forms", "hw", "hw_reading",
                 "body", "seq", "hl_forms", "size")

    def label(self):
        s = '・'.join(self.kana)
        if self.kanji:
            s += '【' + '･'.join(sum(self.kanji, [])) + '】'
        if self.num:
            s += self.num
        return s


HDR = re.compile(r'^(?P<kana>[^【(〔]+?)\s*(?:【(?P<kanji>[^】]*)】)?\s*(?P<num>[IVX]+)?\s*'
                 r'\((?P<rom>[^)]*)\)(?P<extra>[^〔]*)〔(?P<id>[\d-]+)〕\s*$')


def read_text(path):
    raw = open(path, 'rb').read()
    if raw[:2] in (b'\xff\xfe', b'\xfe\xff'):
        t = raw.decode('utf-16')
    elif raw[:3] == b'\xef\xbb\xbf':
        t = raw[3:].decode('utf-8')
    else:
        try:
            t = raw.decode('utf-8')
        except UnicodeDecodeError:
            t = raw.decode('utf-16')
    return t.replace('\r\n', '\n').replace('\r', '\n')


def strip_dots(s):
    return s.replace('…', '').strip()


def parse_entries(text):
    entries = []
    for block in re.split(r'\n\s*\n', text):
        lines = [l for l in block.split('\n') if l.strip()]
        if not lines:
            continue
        m = HDR.match(lines[0].strip())
        if not m:
            continue
        e = Entry()
        e.id = m['id']
        e.seq = int(e.id.replace('-', ''))
        num = m['num'] or ''
        kana_s = m['kana'].strip()
        mm = re.search(r'\s*([IVX]+)$', kana_s)
        if mm and not num:
            num = mm.group(1)
            kana_s = kana_s[:mm.start()]
        e.kana = [k.strip() for k in kana_s.split(',') if k.strip()]
        e.kanji = []
        if m['kanji']:
            for grp in m['kanji'].split(','):
                forms = [ROMAN_TAIL.sub('', f.strip()) for f in grp.split('･') if f.strip()]
                if forms:
                    e.kanji.append(forms)
        e.num = num
        e.rom = m['rom']
        e.extra = m['extra'].strip()
        e.lines = lines[1:]
        e.size = sum(len(l) for l in e.lines)
        # forms (term, reading)
        forms = []
        if e.kanji:
            if len(e.kanji) == len(e.kana):
                pairs = list(zip(e.kanji, e.kana))
            elif len(e.kanji) == 1:
                pairs = [(e.kanji[0], k) for k in e.kana]
            else:
                pairs = [(g, e.kana[0]) for g in e.kanji]
            for grp, kn in pairs:
                for f in grp:
                    forms.append((strip_dots(f), strip_dots(kn)))
            e.hw = strip_dots(e.kanji[0][0])
        else:
            for kn in e.kana:
                forms.append((strip_dots(kn), strip_dots(kn)))
            e.hw = strip_dots(e.kana[0])
        e.hw_reading = strip_dots(e.kana[0])
        seen = set()
        e.forms = []
        for f in forms:
            if f[0] and f not in seen:
                seen.add(f)
                e.forms.append(f)
        entries.append(e)
    return entries

# --------------------------------------------------------------------------- body parsing

SENSE_RE = re.compile(r'^(\d+)\)\s*(:?)\s*')
SUB_RE = re.compile(r'^([а-и])\)\s*(:?)\s*')
LABEL_RE = re.compile(r'^<i>([^<]*)</i>\s*')
ABBR_END = re.compile(r'(?:\b[а-яё]{1,4}\.|т\. ?[пд]\.|-л\.|\.\.)$')


def strip_tail(s):
    s = s.rstrip()
    if s.endswith(';'):
        s = s[:-1].rstrip()
    elif s.endswith('.') and not ABBR_END.search(s):
        s = s[:-1].rstrip()
    return s


def split_phrase(s):
    """Return (jp, ru) if s looks like 'JAPANESE russian', else None."""
    m = re.search(r'[А-Яа-яЁё]|<', s)
    idx = m.start() if m else len(s)
    prefix = s[:idx]
    if not prefix.strip() or not any(is_jp_core(c) for c in prefix):
        return None
    c0 = prefix.lstrip()[0]
    if not (is_jp_core(c0) or c0 in '…『「[(' or c0.isascii() and c0.isalpha()):
        return None
    jp = prefix.rstrip()
    # a dangling opening bracket belongs to the translation
    while jp and jp[-1] in '([«' and jp.count(jp[-1]) > jp.count({'(': ')', '[': ']', '«': '»'}[jp[-1]]):
        jp = jp[:-1].rstrip()
    ru = s[len(jp):].strip()
    return jp.strip(), ru


def parse_line(line):
    s = line.strip()
    it = {"num": None, "sub": None, "colon": False, "labels": [], "idiom": False,
          "kind": "gloss", "text": "", "jp": "", "ru": ""}
    m = SENSE_RE.match(s)
    if m:
        it["num"] = int(m.group(1))
        it["colon"] = bool(m.group(2))
        s = s[m.end():]
    m = SUB_RE.match(s)
    if m and (len(s) == m.end() or not CYR.match(s[m.end():m.end() + 1] or 'x') or True):
        it["sub"] = m.group(1)
        it["colon"] = it["colon"] or bool(m.group(2))
        s = s[m.end():]
    if s.startswith(':'):
        it["colon"] = True
        s = s[1:].strip()
    tmp = s
    labels = []
    idiom = False
    while True:
        m = LABEL_RE.match(tmp)
        if m:
            labels.append(m.group(1))
            tmp = tmp[m.end():]
            continue
        if tmp.startswith(':'):
            tmp = tmp[1:].lstrip()
            continue
        if tmp.startswith('◇'):
            idiom = True
            tmp = tmp[1:].lstrip()
            continue
        break
    ph = split_phrase(tmp) if tmp else None
    if ph:
        it.update(kind="phrase", labels=labels, idiom=idiom, jp=ph[0], ru=strip_tail(ph[1]))
    else:
        if s.startswith('◇'):
            s = s[1:].lstrip()
            it["idiom"] = True
        it["text"] = strip_tail(s)
    return it


def parse_body(e):
    pre, senses = [], []
    cur = pre
    for line in e.lines:
        it = parse_line(line)
        if it["num"] is not None:
            senses.append({"num": it["num"], "items": []})
            cur = senses[-1]["items"]
        cur.append(it)
    e.body = {"pre": pre, "senses": senses}

# --------------------------------------------------------------------------- JP tokenizer


def _match_close(s, i, op, cl):
    depth = 0
    for j in range(i, len(s)):
        if s[j] == op:
            depth += 1
        elif s[j] == cl:
            depth -= 1
            if depth == 0:
                return j
    return -1


def tokenize_jp(s):
    toks = []
    buf = []

    def flush():
        if buf:
            toks.append(("text", ''.join(buf)))
            buf.clear()

    i = 0
    while i < len(s):
        c = s[i]
        if c == '～':
            flush()
            toks.append(("tilde",))
            i += 1
        elif c == '/':
            j = s.find('/', i + 1)
            r = s[i + 1:j] if j > 0 else ''
            if j > 0 and r and all(is_kana(x) or x in 'ー・' for x in r):
                b = ''.join(buf)
                k = len(b)
                while k > 0 and is_kanji(b[k - 1]):
                    k -= 1
                if k < len(b):
                    buf[:] = list(b[:k])
                    flush()
                    toks.append(("ruby", b[k:], kata2hira(r)))
                else:
                    flush()
                    toks.append(("note", kata2hira(r)))
                i = j + 1
            else:
                buf.append(c)
                i += 1
        elif c in '[(':
            cl = ']' if c == '[' else ')'
            j = _match_close(s, i, c, cl)
            inner = s[i + 1:j] if j > 0 else ''
            if j > 0 and not CYR.search(inner) and any(is_jp_core(x) for x in inner):
                flush()
                toks.append(("opt" if c == '[' else "alt", tokenize_jp(inner)))
                i = j + 1
            else:
                buf.append(c)
                i += 1
        else:
            buf.append(c)
            i += 1
    flush()
    return toks


def split_alternatives(jp):
    """split 'A, B' at top level (not inside brackets)"""
    out, depth, cur = [], 0, []
    i = 0
    while i < len(jp):
        c = jp[i]
        if c in '[(':
            depth += 1
        elif c in '])':
            depth -= 1
        if c == ',' and depth == 0 and i + 1 < len(jp) and jp[i + 1] == ' ':
            out.append(''.join(cur).strip())
            cur = []
            i += 2
            continue
        cur.append(c)
        i += 1
    out.append(''.join(cur).strip())
    return [x for x in out if x]

# --------------------------------------------------------------------------- converter


class Converter:
    def __init__(self, entries, phrases=True, previews=True, max_examples=1, jmdict=None):
        self.entries = entries
        self.by_id = {e.id: e for e in entries}
        self.phrases = phrases
        self.previews = previews
        self.max_examples = max_examples
        self.jmdict = jmdict
        self.covered_jmdict = set()
        # reading index: form -> {reading: weight}
        self.index = collections.defaultdict(collections.Counter)
        self.okuri = collections.defaultdict(list)  # kanji-stem -> [(okuri, reading)]
        for e in entries:
            parse_body(e)
            self._extra_forms(e)
            for term, rd in e.forms:
                self.index[term][rd] += e.size + 1
                self.index[rd][rd] += 1
                k = len(term)
                while k > 0 and is_kana(term[k - 1]):
                    k -= 1
                if 0 < k < len(term) and all(is_kanji(c) for c in term[:k]):
                    self.okuri[term[:k]].append((term[k:], rd))
            hl = set(t for t, _ in e.forms) | set(r for _, r in e.forms)
            stems = set()
            for t, _ in e.forms:
                k = len(t)
                while k > 0 and is_kana(t[k - 1]):
                    k -= 1
                if 0 < k < len(t) and any(is_kanji(c) for c in t[:k]):
                    stems.add(t[:k])
            e.hl_forms = sorted((x for x in hl | stems if x), key=len, reverse=True)

    def _extra_forms(self, e):
        """old spellings like '<i>уст.</i> 嗚呼' or '(<i>тж.</i> 敵娼)' become extra lookup forms"""
        for it in e.body["pre"] + [x for s in e.body["senses"] for x in s["items"][:1]]:
            cand = []
            if it["kind"] == "phrase" and not it["ru"] and not it["colon"] and it["labels"]:
                cand = split_alternatives(it["jp"])
            elif it["kind"] == "gloss":
                m = re.match(r'^\(<i>тж\.</i>\s*([^)<А-Яа-я]+)\)', it["text"])
                if m:
                    cand = split_alternatives(m.group(1))
            for c in cand:
                if c and len(c) <= 10 and all(is_kanji(x) or is_kana(x) for x in c):
                    f = (c, e.hw_reading)
                    if f not in e.forms:
                        e.forms.append(f)

    # ------------------------------------------------------------ refs
    def ref_target(self, rid):
        t = self.by_id.get(rid)
        hops = 0
        while t is not None and hops < 3:
            r = self.pure_ref_of_entry(t)
            if not r or r not in self.by_id or self.by_id[r] is t:
                break
            t = self.by_id[r]
            hops += 1
        return t

    def pure_ref_of_entry(self, e):
        items = e.body["pre"] + [x for s in e.body["senses"] for x in s["items"]]
        if len(items) == 1 and items[0]["kind"] == "gloss" and is_pure_ref(items[0]["text"]):
            m = re.search(r'href="#([\d-]+)"', items[0]["text"])
            return m.group(1) if m else None
        return None

    @staticmethod
    def link_query(text):
        m = re.search(r'【([^】]*)】', text)
        if m:
            q = re.split(r'[･,]', m.group(1))[0]
        else:
            q = re.split(r'[(,\d【]', text)[0]
        q = strip_dots(ROMAN_TAIL.sub('', q.strip()))
        return q or text

    def make_link(self, rid, text, content):
        t = self.by_id.get(rid)
        q = t.hw if t is not None else self.link_query(text)
        if t is not None and text and '【' not in text:
            # link text is kana only -> search what the text says (matches target anyway)
            q = t.hw
        return {"tag": "a", "href": "?query=" + urllib.parse.quote(q) + "&wildcards=off",
                "content": content}

    # ------------------------------------------------------------ inline markup
    def markup(self, s, e, refs=None):
        """render warodai inline markup (<i>, <a>) of russian text"""
        out = []
        pos = 0
        for m in re.finditer(r'<i>(.*?)</i>|<a href="#([\d-]+)">(.*?)</a>', s):
            if m.start() > pos:
                out += self.plain(s[pos:m.start()], e)
            if m.group(1) is not None:
                out += self.italic(m.group(1), e)
            else:
                rid, txt = m.group(2), m.group(3)
                if refs is not None:
                    refs.append((rid, txt))
                out.append(self.make_link(rid, txt, txt))
            pos = m.end()
        if pos < len(s):
            out += self.plain(s[pos:], e)
        return out

    def plain(self, s, e):
        """russian text possibly containing japanese fragments"""
        out = []
        for m in re.finditer(r'([\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff々～…]+(?:[/][^/]+/)?)+|[^\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff々～]+', s):
            frag = m.group(0)
            if any(is_jp_core(c) for c in frag):
                out.append({"tag": "span", "lang": "ja", "content": self.jp_nodes(tokenize_jp(frag), e)})
            else:
                out.append(frag)
        return out

    def italic(self, s, e):
        toks = s.strip().rstrip(':').split()
        clean = [t for t in toks]
        if clean and all(t in ABBR for t in clean) and not any(t in NON_PILL for t in clean):
            nodes = [self.pill(t) for t in clean]
            if s.strip().endswith(':'):
                nodes.append(": ")
            return nodes
        return [{"tag": "span", "style": S_NOTE, "content": self.plain(s, e)}]

    @staticmethod
    def pill(t):
        cat, title = ABBR[t]
        return {"tag": "span", "title": title, "data": {"code": t},
                "style": dict(S_PILL_BASE, backgroundColor=PILL_COLORS[cat]), "content": t.rstrip('.')}

    def labels_nodes(self, labels, e):
        out = []
        for lb in labels:
            out += self.italic(lb, e)
            out.append(" ")
        return out

    # ------------------------------------------------------------ japanese rendering
    def highlight_text(self, s, e):
        if not s:
            return []
        forms = e.hl_forms if e is not None else []
        out = []
        i = 0
        buf = ''
        while i < len(s):
            hit = None
            for f in forms:
                if s.startswith(f, i):
                    hit = f
                    break
            if hit and (len(hit) > 1 or is_kanji(hit[0])):
                if buf:
                    out.append(buf)
                    buf = ''
                out.append({"tag": "span", "style": S_KEY, "data": {"content": "example-keyword"}, "content": hit})
                i += len(hit)
            else:
                buf += s[i]
                i += 1
        if buf:
            out.append(buf)
        return out

    def jp_nodes(self, toks, e):
        out = []
        for t in toks:
            k = t[0]
            if k == "text":
                out += self.highlight_text(t[1], e)
            elif k == "tilde":
                out.append({"tag": "span", "style": S_KEY, "data": {"content": "example-keyword"},
                            "content": e.hw if e is not None else '～'})
            elif k == "ruby":
                out.append({"tag": "ruby", "content": [t[1], {"tag": "rt", "content": t[2]}]})
            elif k == "note":
                out.append({"tag": "span", "style": S_SMALL, "content": "(" + t[1] + ")"})
            elif k == "opt":
                out += [{"tag": "span", "style": S_SMALL, "content": "["}] + self.jp_nodes(t[1], e) + \
                       [{"tag": "span", "style": S_SMALL, "content": "]"}]
            elif k == "alt":
                out += [{"tag": "span", "style": S_SMALL, "content": "("}] + self.jp_nodes(t[1], e) + \
                       [{"tag": "span", "style": S_SMALL, "content": ")"}]
        return out

    # ------------------------------------------------------------ items
    @staticmethod
    def _plural_examples(n):
        m10, m100 = n % 10, n % 100
        if m10 == 1 and m100 != 11:
            word = "пример"
        elif 2 <= m10 <= 4 and not (12 <= m100 <= 14):
            word = "примера"
        else:
            word = "примеров"
        return f"Ещё {n} {word}"

    def _flush_examples(self, ex_buf, out):
        if not ex_buf:
            return
        limit = self.max_examples
        if limit <= 0 or len(ex_buf) <= limit:
            for unit in ex_buf:
                out.extend(unit)
        else:
            for unit in ex_buf[:limit]:
                out.extend(unit)
            rest = [node for unit in ex_buf[limit:] for node in unit]
            out.append({
                "tag": "details",
                "style": {"marginTop": "0.2em", "marginBottom": "0.2em"},
                "data": {"content": "extra-examples"},
                "content": [
                    {"tag": "summary",
                     "style": {"cursor": "pointer", "fontSize": "0.85em", "color": "#8c8c8c"},
                     "content": self._plural_examples(len(ex_buf) - limit)},
                    *rest
                ]
            })
        ex_buf.clear()

    def render_items(self, items, e, depth):
        out = []
        ex_buf = []
        for it in items:
            refs = []
            prefix = []
            if it["sub"]:
                self._flush_examples(ex_buf, out)
                prefix.append({"tag": "span", "style": {"fontWeight": "bold"}, "content": it["sub"] + ") "})
            if it["kind"] == "phrase":
                box_style = S_IDIOM_BOX if it["idiom"] else S_EX_BOX
                ja = []
                if it["idiom"]:
                    ja.append({"tag": "span", "style": {"color": "rgba(230,140,30,1)"}, "content": "◇ "})
                ja += self.jp_nodes(tokenize_jp(it["jp"]), e)
                content = [{"tag": "div", "lang": "ja", "style": S_EX_JA, "data": {"content": "example-sentence-a"},
                            "content": prefix + ja}]
                ru = self.labels_nodes([l for l in it["labels"] if l.rstrip(':') != 'связ.'], e)
                if it["ru"]:
                    ru += self.markup(it["ru"], e, refs)
                if ru:
                    content.append({"tag": "div", "style": S_EX_RU, "data": {"content": "example-sentence-b"},
                                    "content": ru})
                node = {"tag": "div", "style": box_style,
                        "data": {"content": "idiom" if it["idiom"] else "example-sentence"}, "content": content}
                pure = is_pure_ref(it["ru"])
                xrefs = self.previews_for(refs, open_=pure) if (depth == 0 and self.previews and refs) else []
                if (it["colon"] and not it["ru"]) or it["sub"]:
                    self._flush_examples(ex_buf, out)
                    out.append(node)
                    out.extend(xrefs)
                else:
                    ex_buf.append([node] + xrefs)
            else:
                if not it["text"]:
                    continue
                self._flush_examples(ex_buf, out)
                nodes = self.markup(it["text"], e, refs)
                out.append({"tag": "div", "data": {"content": "gloss"}, "content": prefix + nodes})
                pure = is_pure_ref(it["text"])
                if depth == 0 and self.previews and refs:
                    out += self.previews_for(refs, open_=pure)
        self._flush_examples(ex_buf, out)
        return out

    def previews_for(self, refs, open_):
        out = []
        seen = set()
        for rid, txt in refs:
            if rid in seen:
                continue
            seen.add(rid)
            t = self.ref_target(rid)
            if t is None:
                continue
            body = self.render_ref_body(t, txt)
            if not body:
                continue
            head = [{"tag": "span", "style": {"fontWeight": "bold"}, "content": "→ "},
                    self.make_link(t.id, t.label(), {"tag": "span", "lang": "ja", "content": t.label()}),
                    {"tag": "span", "style": S_SMALL, "content": " (" + t.rom + ")"}]
            if open_:
                out.append({"tag": "div", "style": S_REF_BOX, "data": {"content": "xref"},
                            "content": [{"tag": "div", "content": head}] + body})
            else:
                out.append({"tag": "details", "style": S_REF_BOX, "data": {"content": "xref"},
                            "content": [{"tag": "summary", "content": head}] + body})
        return out

    def render_ref_body(self, t, txt):
        m = re.match(r'^[^【\d(]*(?:【[^】]*】)?(?P<num>\d+)?(?:\((?P<ph>.*)\))?$', txt or '')
        num = int(m.group('num')) if m and m.group('num') else None
        ph = m.group('ph') if m else None
        if ph:
            items = [x for x in t.body["pre"] + [y for s in t.body["senses"] for y in s["items"]]
                     if x["kind"] == "phrase" and x["jp"].replace(' ', '') == ph.replace(' ', '')]
            if items:
                return self.render_items(items, t, 1)
        if num:
            for s in t.body["senses"]:
                if s["num"] == num:
                    return [{"tag": "div", "content": [{"tag": "span", "style": S_SENSE_NUM, "content": f"{num})"}]
                             + self.render_items(s["items"], t, 1)}]
        return self.render_body(t, 1)

    def render_body(self, e, depth, skip_pre_forms=False):
        out = []
        pre = e.body["pre"]
        if skip_pre_forms:
            pre = [x for x in pre if not (x["kind"] == "phrase" and x["colon"] and not x["ru"])]
        out += self.render_items(pre, e, depth)
        senses = e.body["senses"]
        if senses:
            lis = []
            for s in senses:
                lis.append({"tag": "li", "data": {"content": "sense"}, "style": {"marginBottom": "0.15em"},
                            "content": self.render_items(s["items"], e, depth)})
            out.append({"tag": "ol", "style": {"marginTop": "0.1em", "marginBottom": "0.1em",
                                               "paddingLeft": "1.4em"}, "content": lis})
        return out

    def match_jmdict(self, e):
        if not self.jmdict:
            return None
        by_pair = self.jmdict["by_pair"]
        by_kana = self.jmdict["by_kana"]
        entries = self.jmdict["entries"]
        hits = []
        seen = set()
        for term, rd in e.forms:
            for seq in by_pair.get((term, rd), ()):
                if seq not in seen:
                    seen.add(seq)
                    hits.append(entries[seq])
        if not hits and not e.kanji:
            for _, rd in e.forms:
                for seq in by_kana.get(rd, ()):
                    if seq not in seen:
                        seen.add(seq)
                        hits.append(entries[seq])
        if not hits:
            return None
        for h in hits:
            self.covered_jmdict.add(h["id"])
        if len(hits) == 1:
            return hits[0]
        # Prefer the JMdict entry whose POS agrees with our heuristic
        guess = set(guess_rules_entry(e).split())
        if guess:
            for h in hits:
                if set(jmdict_rules(h["pos"]).split()) & guess:
                    return h
        return hits[0]

    def render_entry(self, e, jm=None):
        top = []
        if e.extra:
            ex = e.extra.strip('[]')
            top.append({"tag": "span", "title": ex,
                        "style": dict(S_PILL_BASE, backgroundColor=PILL_COLORS["geo"]), "content": ex})
        if jm:
            top.extend(jmdict_pills(jm["pos"], jm["misc"] + jm.get("field", [])))
        top.append({"tag": "span", "style": S_SMALL, "content": "[" + e.rom + "]" + (" " + e.num if e.num else "")})
        content = [{"tag": "div", "data": {"content": "header"}, "content": top}] + self.render_body(e, 0)
        return {"type": "structured-content", "content": content}

    # ------------------------------------------------------------ readings
    def resolve_text(self, s, e):
        hw = {t: r for t, r in e.forms}
        out = []
        i = 0
        n = len(s)
        while i < n:
            c = s[i]
            if not is_kanji(c):
                out.append(c)
                i += 1
                continue
            got = None
            for L in range(min(n, i + 12), i, -1):
                sub = s[i:L]
                if sub in hw:
                    got = (L, hw[sub])
                    break
                if is_kanji(sub[-1]) and L < n and is_kana(s[L]):
                    # possible okurigana continuation
                    cands = set()
                    for ok, rd in self.okuri.get(sub, ()):
                        if s.startswith(ok[:-1], L) and rd.endswith(ok):
                            cands.add(rd[:len(rd) - len(ok)])
                    if len(cands) == 1:
                        got = (L, cands.pop())
                        break
                    if len(cands) > 1:
                        return None
                r = self.pick(sub)
                if r is not None:
                    got = (L, r)
                    break
            if got is None:
                return None
            out.append(got[1])
            i = got[0]
        return ''.join(out)

    def pick(self, sub):
        c = self.index.get(sub)
        if not c:
            return None
        if len(sub) == 1:
            # single kanji are highly ambiguous: only trust unambiguous ones
            if sub in SINGLE_KANJI:
                return SINGLE_KANJI[sub]
            return next(iter(c)) if len(c) == 1 else None
        mc = c.most_common(2)
        if len(mc) == 1 or mc[0][1] >= 3 * mc[1][1]:
            return mc[0][0]
        return None

    def variants(self, toks, e, limit=8):
        """expand tokens into [(surface, reading or None)]"""
        out = []
        for surf, pieces in self._expand(toks, e, limit):
            out.append((surf, self._reading(pieces, e)))
        return out

    def _expand(self, toks, e, limit):
        # pieces: list of ('r', known_reading) / ('t', text_to_resolve)
        res = [("", [])]
        for t in toks:
            k = t[0]
            if k == "note":
                continue
            if k == "alt":
                alts = self._expand(t[1], e, limit)
                new = []
                for surf, pc in res:
                    new.append((surf, pc))
                    for asurf, _ in alts:
                        rep = replace_tail(surf, asurf)
                        if rep is not None:
                            new.append((rep, [("t", rep)]))
                res = new[:limit]
                continue
            if k == "text":
                opts = [(t[1], [("t", t[1])])]
            elif k == "tilde":
                opts = [(e.hw, [("r", e.hw_reading)])]
            elif k == "ruby":
                opts = [(t[1], [("r", t[2])])]
            else:  # opt
                opts = self._expand(t[1], e, limit) + [("", [])]
            res = [(s + os, pc + opc) for s, pc in res for os, opc in opts][:limit]
        return res

    def _reading(self, pieces, e):
        out = []
        buf = ""
        for kind, v in pieces + [("r", "")]:
            if kind == "t":
                buf += v
                continue
            if buf:
                r = self.resolve_text(buf, e)
                if r is None:
                    return None
                out.append(r)
                buf = ""
            out.append(v)
        return ''.join(out)
    # ------------------------------------------------------------ output rows
    def rows(self):
        for e in self.entries:
            jm = self.match_jmdict(e)
            gloss = self.render_entry(e, jm=jm)
            rules = (jmdict_rules(jm["pos"]) if jm else "") or guess_rules_entry(e)
            for term, rd in e.forms:
                yield [term, rd if rd != term else "", "", rules, 0, [gloss], e.seq, ""]
            if self.phrases:
                yield from self.phrase_rows(e)

    def export_jmdict_jsonl(self, out_path, missing_only=True):
        if not self.jmdict:
            raise ValueError("--export-missing / --export-all requires --jmdict")
        if missing_only and not self.covered_jmdict:
            for e in self.entries:
                self.match_jmdict(e)
        n_total = len(self.jmdict["entries"])
        n_out = 0
        with open(out_path, 'w', encoding='utf-8') as f:
            for seq, obj in self.jmdict["entries"].items():
                if missing_only and seq in self.covered_jmdict:
                    continue
                n_out += 1
                rec = {
                    "id": seq,
                    "k": obj["k"],
                    "r": obj["r"],
                    "pos": obj["pos"],
                    "misc": obj["misc"],
                    "senses": obj["senses"],
                }
                f.write(json.dumps(rec, ensure_ascii=False) + '\n')
        print(f"JMdict total={n_total}, matched_warodai={len(self.covered_jmdict)}, "
              f"exported={n_out} -> {out_path}", file=sys.stderr)

    def export_missing_jmdict(self, out_path):
        self.export_jmdict_jsonl(out_path, missing_only=True)

    def jmdict_ru_rows(self, ru_jsonl_path, skip_covered=True, examples=None):
        if not self.jmdict:
            raise ValueError("--jmdict-ru requires --jmdict")
        entries = self.jmdict["entries"]
        n_added = 0
        n_with_ex = 0
        with open(ru_jsonl_path, 'r', encoding='utf-8') as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    rec = json.loads(line)
                except json.JSONDecodeError:
                    continue
                seq = int(rec["id"])
                if skip_covered and seq in self.covered_jmdict:
                    continue
                jm = entries.get(seq)
                if not jm:
                    continue
                ru_senses = rec.get("senses") or []
                if not ru_senses:
                    continue
                top = [{"tag": "span", "title": "Добавлено и переведено из JMdict",
                        "data": {"code": "JMdict"},
                        "style": dict(S_PILL_BASE, backgroundColor="#2b6cb0"), "content": "JMdict"}]
                top.extend(jmdict_pills(jm["pos"], jm["misc"] + jm.get("field", [])))
                lis = []
                for idx, s_tr in enumerate(ru_senses):
                    if isinstance(s_tr, list):
                        text = "; ".join(str(x).strip() for x in s_tr if str(x).strip())
                    else:
                        text = str(s_tr).strip()
                    if not text:
                        continue
                    s_pills = []
                    if idx < len(jm["senses"]):
                        s_meta = jm["senses"][idx]
                        s_pills = jmdict_pills(
                            [p for p in s_meta["pos"] if p in ("vt", "vi")],
                            [m for m in s_meta["misc"] if m in ("uk",)]
                        )
                    line_nodes = []
                    for p in s_pills:
                        line_nodes.append(p)
                    if s_pills:
                        line_nodes.append(" ")
                    line_nodes.append(text)
                    lis.append({"tag": "li", "data": {"content": "sense"},
                                "style": {"marginBottom": "0.15em"},
                                "content": [{"tag": "div", "data": {"content": "gloss"}, "content": line_nodes}]})
                if not lis:
                    continue
                body = [{"tag": "div", "data": {"content": "header"}, "content": top},
                        {"tag": "ol", "style": {"marginTop": "0.1em", "marginBottom": "0.1em",
                                                "paddingLeft": "1.4em"}, "content": lis}]
                if examples:
                    exs = _find_examples(jm, examples)
                    if exs:
                        n_with_ex += 1
                        ex_units = [[_render_tatoeba_box(ja, ru, surf)] for ja, ru, surf in exs]
                        self._flush_examples(ex_units, body)
                gloss = {"type": "structured-content", "content": body}
                rules = jmdict_rules(jm["pos"])
                for term, rd in jm["pairs"]:
                    yield [term, rd if rd != term else "", "", rules, 0, [gloss], 100000000 + seq, ""]
                n_added += 1
        print(f"added {n_added} translated JMdict entries ({n_with_ex} with examples)", file=sys.stderr)

    def phrase_rows(self, e):
        items = []
        for it in e.body["pre"]:
            items.append((it, None))
        for s in e.body["senses"]:
            gl = next((x for x in s["items"] if x["kind"] == "gloss" and x["text"]), None)
            for it in s["items"]:
                items.append((it, (s["num"], gl)))
        has_senses = bool(e.body["senses"])
        for it, ctx in items:
            if it["kind"] != "phrase":
                continue
            if not it["ru"]:
                # ': ～たる, ～とした' in the preamble -> the forms carry the whole article
                if it["colon"] and ctx is None and (has_senses or True):
                    body = self.render_body(e, 0, skip_pre_forms=True)
                    if not body:
                        continue
                    content = body
                    ru_text = first_gloss_text(e)
                else:
                    continue
            else:
                refs = []
                ru = self.labels_nodes([l for l in it["labels"] if l.rstrip(':') != 'связ.'], e)
                ru += self.markup(it["ru"], e, refs)
                content = [{"tag": "div", "data": {"content": "gloss"}, "content": ru}]
                if self.previews and refs:
                    content += self.previews_for(refs, open_=is_pure_ref(it["ru"]))
                ru_text = it["ru"]
            src = [{"tag": "span", "style": S_SMALL, "content": "из статьи "},
                   self.make_link(e.id, e.label(), {"tag": "span", "lang": "ja", "content": e.label()})]
            if ctx and ctx[1] is not None:
                src.append({"tag": "span", "style": S_SMALL, "content": f" — {ctx[0]}) "})
                src += [{"tag": "span", "style": S_SMALL, "content": self.markup(ctx[1]["text"], e)}]
            elif ctx:
                src.append({"tag": "span", "style": S_SMALL, "content": f" — {ctx[0]})"})
            content = list(content) + [{"tag": "div", "style": dict(S_EX_BOX, marginTop="0.4em"),
                                        "data": {"content": "source"}, "content": src}]
            if it["idiom"]:
                content.insert(0, {"tag": "div", "content": [{"tag": "span", "title": "идиома",
                                   "style": dict(S_PILL_BASE, backgroundColor="#c77a1a"), "content": "◇ идиома"}]})
            gloss = {"type": "structured-content", "content": content}
            seen = set()
            for alt in split_alternatives(it["jp"]):
                for surf, rd in self.variants(tokenize_jp(alt), e):
                    term = clean_term(surf)
                    if not term or not any(is_jp_core(c) for c in term) or len(term) > 40:
                        continue
                    rd = clean_term(rd, strip_particle=len(surf.lstrip('…')) != len(surf)) if rd else ""
                    if rd and len(rd) < 1:
                        rd = ""
                    if term in seen:
                        continue
                    seen.add(term)
                    rules = guess_rules(term, rd or term, ru_text)
                    yield [term, rd if rd != term else "", "", rules, 0, [gloss], -1, ""]


def _cat(a, b):
    return a + b


def replace_tail(surf, alt):
    """'芽を出す' + alternative '吹く' -> '芽を吹く' (heuristic)"""
    n = len(alt)
    for L in (n, n - 1, n + 1, n - 2, n + 2):
        if L <= 0 or L > len(surf):
            continue
        seg = surf[len(surf) - L:]
        if seg[0] in PARTICLES and not alt[0] in PARTICLES:
            continue
        if is_kanji(seg[0]) or is_kata(seg[0]) or L == len(surf) or surf[len(surf) - L - 1] in PARTICLES:
            return surf[:len(surf) - L] + alt
    return None


def clean_term(s, strip_particle=True):
    if s is None:
        return None
    s = s.strip()
    lead = s.startswith('…')
    s = s.strip('…').strip()
    if lead and strip_particle:
        for p in ('から', 'より', 'まで', 'の', 'を', 'に', 'へ', 'が', 'と', 'で', 'は', 'も'):
            if s.startswith(p) and len(s) > len(p) + 1:
                s = s[len(p):]
                break
    s = re.sub(r'[『』「」]', '', s)
    s = s.rstrip('、,')
    return s.strip()


def is_pure_ref(s):
    if not s or '<a ' not in s:
        return False
    t = re.sub(r'<a [^>]*>.*?</a>', '', s)
    t = re.sub(r'</?i>', '', t)
    t = re.sub(r'\b(см|ср|тж|кн|уст|прост|разг|связ|поэт|вежл|обр|перен|ист|буд|эпист)\.', '', t)
    t = re.sub(r'[\s,.;:]|и т\. п', '', t)
    return t == ''


def first_gloss_text(e):
    for s in e.body["senses"]:
        for it in s["items"]:
            if it["kind"] == "gloss" and it["text"]:
                return it["text"]
            if it["kind"] == "phrase" and it["ru"]:
                return it["ru"]
    for it in e.body["pre"]:
        if it["kind"] == "gloss" and it["text"]:
            return it["text"]
        if it["kind"] == "phrase" and it["ru"]:
            return it["ru"]
    return ""


RU_VERB = re.compile(r'(ть|ться|ти|тись|чь|чься)$')
RU_ADJ = re.compile(r'(ый|ий|ой|ая|яя|ое|ее|ые|ие)$')
I_ROW = set('いきぎしじちぢにひびぴみりえけげせぜてでねへべぺめれ')


def first_ru_word(text):
    t = re.sub(r'<i>.*?</i>', ' ', text or '')
    t = re.sub(r'<[^>]+>', ' ', t)
    t = re.sub(r'\([^)]*\)|\[[^\]]*\]', ' ', t)
    t = t.replace('\u0301', '')
    m = re.search(r'[А-Яа-яЁё-]+', t)
    return m.group(0).lower() if m else ''


def guess_rules(term, reading, ru):
    if term.endswith('する') or term.endswith('為る'):
        return "vs"
    if term in ('くる', '来る') or term.endswith('てくる') or term.endswith('て来る'):
        return "vk"
    if term.endswith('ずる'):
        return "vz"
    w = first_ru_word(ru)
    last = term[-1]
    if last in 'うくぐすつぬぶむる' and RU_VERB.search(w):
        if last == 'る':
            src = reading if reading and is_kana(reading[-1]) else term
            if len(src) >= 2 and src[-2] in I_ROW:
                return "v1 v5"
            if len(src) >= 2 and is_kanji(src[-2]):
                return "v1 v5"
        return "v5"
    if last == 'い' and (term.endswith('ない') or term.endswith('しい') or RU_ADJ.search(w)):
        return "adj-i"
    return ""


def guess_rules_entry(e):
    term, rd = e.forms[0]
    return guess_rules(term, rd, first_gloss_text(e))

# --------------------------------------------------------------------------- main


def load_examples(path):
    by_pair = collections.defaultdict(list)
    by_word = collections.defaultdict(list)
    with open(path, 'r', encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            w, r, exs = rec["w"], rec.get("r", ""), rec["ex"]
            if r:
                by_pair[(w, r)].extend(exs)
            by_word[w].extend(exs)
    return by_pair, by_word


def _find_examples(jm, examples, limit=3):
    by_pair, by_word = examples
    out = []
    seen = set()
    for term, rd in jm["pairs"]:
        for item in by_pair.get((term, rd), ()):
            if item[0] not in seen:
                seen.add(item[0])
                out.append(item)
                if len(out) >= limit:
                    return out
    for term, _ in jm["pairs"]:
        for item in by_word.get(term, ()):
            if item[0] not in seen:
                seen.add(item[0])
                out.append(item)
                if len(out) >= limit:
                    return out
    return out


def _render_tatoeba_box(ja, ru, surf):
    if surf and surf in ja:
        i = ja.find(surf)
        ja_nodes = []
        if i > 0:
            ja_nodes.append(ja[:i])
        ja_nodes.append({"tag": "span", "style": S_KEY, "data": {"content": "example-keyword"}, "content": surf})
        if i + len(surf) < len(ja):
            ja_nodes.append(ja[i + len(surf):])
    else:
        ja_nodes = [ja]
    return {
        "tag": "div",
        "style": S_EX_BOX,
        "data": {"content": "example-sentence"},
        "content": [
            {"tag": "div", "lang": "ja", "style": S_EX_JA, "data": {"content": "example-sentence-a"}, "content": ja_nodes},
            {"tag": "div", "style": S_EX_RU, "data": {"content": "example-sentence-b"}, "content": [ru]},
        ],
    }


def build(src, out, title, phrases=True, previews=True, max_examples=1,
          jmdict_path=None, export_missing=None, export_all=None,
          jmdict_ru=None, only_jmdict_ru=False, examples_path=None, bank_size=10000):
    jmdict = None
    if jmdict_path:
        print(f"loading JMdict from {jmdict_path}...", file=sys.stderr)
        jmdict = load_jmdict(jmdict_path)
        print(f"loaded {len(jmdict['entries'])} JMdict entries", file=sys.stderr)
    entries = parse_entries(read_text(src)) if (not only_jmdict_ru or export_missing) else []
    if entries:
        print(f"parsed {len(entries)} articles", file=sys.stderr)
    conv = Converter(entries, phrases=phrases, previews=previews, max_examples=max_examples, jmdict=jmdict)
    if export_missing:
        conv.export_jmdict_jsonl(export_missing, missing_only=True)
    if export_all:
        conv.export_jmdict_jsonl(export_all, missing_only=False)
    if (export_missing or export_all) and not out:
        return
    today = datetime.date.today().isoformat()
    index = {
        "title": title,
        "revision": f"warodai2yomitan-{today}",
        "format": 3,
        "sequenced": True,
        "author": "WARODAI (warodai.ru); converted by warodai2yomitan.py",
        "url": "https://warodai.ru/",
        "description": "Большой японско-русский словарь WARODAI в формате Yomitan: примеры в рамках, "
                       "выделение заглавного слова, раскрытые ссылки «см.», устойчивые выражения отдельными статьями.",
        "attribution": "WARODAI — CC BY-NC-ND 3.0, http://creativecommons.org/licenses/by-nc-nd/3.0/",
        "sourceLanguage": "ja",
        "targetLanguage": "ru",
    }
    n_rows = 0
    n_phr = 0
    examples = load_examples(examples_path) if examples_path else None
    def iter_all():
        if not only_jmdict_ru:
            yield from conv.rows()
        if jmdict_ru:
            yield from conv.jmdict_ru_rows(jmdict_ru, skip_covered=not only_jmdict_ru, examples=examples)

    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr("index.json", json.dumps(index, ensure_ascii=False, indent=1))
        bank = []
        bank_no = 1
        for row in iter_all():
            bank.append(row)
            n_rows += 1
            if row[6] == -1:
                n_phr += 1
            if len(bank) >= bank_size:
                z.writestr(f"term_bank_{bank_no}.json", json.dumps(bank, ensure_ascii=False, separators=(',', ':')))
                bank_no += 1
                bank = []
        if bank:
            z.writestr(f"term_bank_{bank_no}.json", json.dumps(bank, ensure_ascii=False, separators=(',', ':')))
    print(f"wrote {n_rows} terms ({n_phr} phrase entries) -> {out}", file=sys.stderr)


def main():
    ap = argparse.ArgumentParser(description="Convert WARODAI to a Jitendex-style Yomitan dictionary")
    ap.add_argument("src", help="warodai.txt (UTF-16 or UTF-8)")
    ap.add_argument("-o", "--out", default="warodai_yomitan.zip")
    ap.add_argument("--title", default="WARODAI (JP-RU)")
    ap.add_argument("--no-phrases", action="store_true", help="do not create separate entries for phrases")
    ap.add_argument("--no-previews", action="store_true", help="do not quote referenced articles inline")
    ap.add_argument("--max-examples", type=int, default=1,
                    help="visible examples per sense before collapsing the rest (0 = show all)")
    ap.add_argument("--jmdict", metavar="PATH", help="JMdict_e.gz or JMdict.xml for grammar pills and exact rules")
    ap.add_argument("--export-missing", metavar="JSONL", help="export JMdict entries missing from WARODAI to JSONL")
    ap.add_argument("--export-all", metavar="JSONL", help="export ALL JMdict entries to JSONL")
    ap.add_argument("--jmdict-ru", metavar="JSONL", help="translated JMdict JSONL cache to include")
    ap.add_argument("--examples", metavar="JSONL", help="tatoeba_jp_ru.jsonl example sentences for JMdict entries")
    ap.add_argument("--only-jmdict-ru", action="store_true", help="build zip containing only --jmdict-ru entries")
    ap.add_argument("--dump", metavar="TERM", help="debug: print rows for TERM as JSON and exit")
    a = ap.parse_args()
    if a.dump:
        sys.stdout.reconfigure(encoding='utf-8')
        jm = load_jmdict(a.jmdict) if a.jmdict else None
        conv = Converter(parse_entries(read_text(a.src)), phrases=not a.no_phrases,
                         previews=not a.no_previews, max_examples=a.max_examples, jmdict=jm)
        for row in conv.rows():
            if row[0] == a.dump:
                print(json.dumps(row, ensure_ascii=False, indent=1))
        return
    build(a.src, a.out, a.title, phrases=not a.no_phrases,
          previews=not a.no_previews, max_examples=a.max_examples,
          jmdict_path=a.jmdict, export_missing=a.export_missing, export_all=a.export_all,
          jmdict_ru=a.jmdict_ru, only_jmdict_ru=a.only_jmdict_ru, examples_path=a.examples)


if __name__ == "__main__":
    main()
