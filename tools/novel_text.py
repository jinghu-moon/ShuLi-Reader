"""Original, deterministic Chinese serial fiction for layout stress tests.

Only aggregate length quantiles and dialogue frequencies informed the rhythm.
Each visit has its own cast, destination, document and paired questions/answers.
"""
from __future__ import annotations

from collections.abc import Iterator
from itertools import pairwise
from random import Random

SEED = "shuli-harbour-v1"
SURNAMES = "陈秦顾方罗胡余谢何齐叶苗唐宋陆沈林苏周许江赵钟袁蒋夏温丁高徐邓韩田朱梁程窦凌傅石杜"
NAMES = "澄 行舟 知遥 青禾 穗 明远 砚 予安 冉 舒 白帆 嘉宁 小满 星河 知夏 岚 一鸣 云起 晴 安然 越 南枝 清和 望 远山 竹 书雅 萤 池 锦 岩".split()
SUFFIXES = "师傅 姨 伯 婶 叔 掌柜 大爷 老师 阿婆 先生 大夫 大姐 阿姨 爷爷 奶奶".split()
ROOTS = "青石 石榴 白沙 望潮 东浦 桃花 三桥 北塘 长乐 柳树 南塘 杏林 双井 榆钱 月牙 松风 荷香 百花 青云 枫林 平安 桂香 金溪 桂花 石门 永宁 芦苇 紫竹 白鹭 枇杷 芳草 莲花 海棠 双溪 柳溪".split()
PLACES = [root + suffix for root in ROOTS for suffix in "渡 巷 湾 街 坞 亭 镇 坊 村 埠 里 滩 桥 港 岭".split()]
SITES = "钟表铺 旧茶楼 修车铺 小书店 绸缎庄 照相馆 粮站 药铺 裁缝店 邮局 木器行 戏院 小旅馆 客栈 酱园 印刷厂 竹器铺 供销社".split()
PAPERS = "水路图 合影 旧船票 码头平面图 节目单 寻人启事 手绘地图 接货单 老照片 电影海报 剪报 邀请函 车票 旧日历 明信片 借书证 设计稿 通行证".split()
TIMES = "那年开春 端午那天 腊月初八 涨水那年 中秋前后 大年初二 通车那天 去年冬天 入梅那天 头一回试航那天 戏班离开的那晚".split()
CLUES = "半个红章 一行铅笔字 一小块墨迹 两个蓝色的圈 一串歪歪扭扭的数字 一个模糊的手印 一道斜线 一个小小的五角星 几笔褪了色的批注".split()
SOUNDS = "渡船的汽笛声 清脆的车铃声 修伞人的吆喝声 卖糖人的梆子声 隔壁传来的琴声 石板路上的脚步声 早班车的喇叭声 屋檐下的风铃声".split()
OBJECTS = "搪瓷杯 旧台灯 竹编的笔筒 铜镇纸 铁皮饼干盒 暖水壶 白瓷茶壶 老式收音机 绿漆木匣 玻璃糖罐 小闹钟".split()

# Approximate paragraph length deciles, then p95, p99 and the long tail.
NARRATION = (5, 19, 27, 34, 41, 48, 54, 62, 72, 86, 98, 121, 175)
DIALOGUE = (4, 20, 30, 38, 46, 54, 62, 72, 86, 101, 119, 159, 240)


def length_goal(rng: Random, dialogue: bool) -> int:
    q = DIALOGUE if dialogue else NARRATION
    percentile = rng.randrange(100)
    i = min(percentile // 10, 9) + (percentile >= 95) + (percentile >= 99)
    # Travel scenes tend to be short. Leave some room for longer interview paragraphs.
    return rng.randint(q[i], q[i + 1]) + (5 if 2 <= i <= 9 else 0)


def journey(rng: Random, a: str, place: str) -> Iterator[str]:
    """An encounter on the way to an interview."""
    pick = rng.choice
    b = pick(SURNAMES) + pick(SUFFIXES)
    vehicle = pick("班车 轮渡 快艇 客船 公交车 小巴".split())
    job = pick("挎着篮子的阿婆 背着画板的姑娘 戴草帽的大叔 推着自行车的小伙子 正在收摊的果贩".split())
    snack = pick("桂花糕 千层饼 酥糖 芝麻烧饼 栗子糕 鲜肉馄饨 红豆年糕 槐花饼 酒酿圆子 糯米团子 汤包 藕粉".split())
    tree = pick("香樟树 海棠树 老槐树 榕树 柳树 银杏树 枣树 梧桐树 橘树 桂花树".split())
    stop = pick("石阶 牌坊 长廊 报亭 货栈 票房 鱼市 候船室 钟楼 仓库 戏台 鼓楼 面馆 小广场".split())
    way = pick("抄近道 顺着石板路 沿河 贴着围墙 朝西 往回".split())
    minutes = rng.randint(10, 45)
    yield pick((
        f"去{place}的路上，{a}睡过了头，迷迷糊糊地听见有人报站，猛地睁开眼睛，发现身边的座位已经空了大半。",
        f"赶上了！{a}松了口气，去{place}的{vehicle}一天只有两趟，错过这一趟，就得在镇上住一夜了……",
        f"清晨的雾气还没散，{place}就已经热闹起来了，{stop}旁边新支起一口大锅，蒸汽里夹着一股甜香。",
        f"{a}出门走得急，到了{place}才发觉，竟把刚买的那份{snack}落在了{vehicle}上！",
        f"对{a}来说，{place}这个名字并不陌生，小时候跟着外婆走亲戚，总要在这里换乘一趟{vehicle}。",
        f"再往前就是{place}了。",
    ))
    if rng.random() < .68:
        yield pick((
            f"在{stop}前，{a}犯了难。",
            f"按照{b}画的草图，{stop}前面本该有座小桥，可{a}来回转了两圈，愣是没找着，难不成连桥也能搬走？",
            f"路边种着两排{tree}，枝叶交叠，把头顶的阳光筛得细碎，落在人肩上，随着脚步一晃一晃的。{a}沿着树荫走到{stop}跟前，才发现路口多了一道围栏。",
            f"路牌呢？{a}站在{stop}对面，眯着眼找了半天，眼前只有一排五颜六色的广告牌。",
        ))
    if rng.randrange(2):
        yield pick((
            f"“劳驾，去{place}老街怎么走？”{a}叫住了一个{job}，把随身带的草图递了过去。",
            f"“这条路还能走吗？听说{stop}前头挖了道沟，连自行车也过不去……”{a}朝旁边的{job}打听起来。",
            f"{a}试探着问身边的{job}：“听说这儿修路呢，去老街得绕道了？”",
            f"“去{place}老街，该往哪边走呢……”{a}正犯嘀咕，旁边的{job}忽然停了下来。",
        ))
        yield pick((
            f"“去老街？从{stop}这儿{way}走，瞧见那棵{tree}就往左拐，几步路就到了！”",
            f"“跟我走吧！”那人倒是热心，伸手替{a}提过行李，又指了指不远处的{stop}，“瞧见没，过去就是。”",
            f"“别绕远了！你看，就从{stop}旁边穿过去，有条小巷，走到头就是老街，连{minutes}分钟都用不了。”",
            f"“你也是来赶集的吧？正好，咱们顺路！”那人笑眯眯地朝{a}招了招手。",
        ))
    else:
        yield pick((
            f"“{a}！”忽然有人从背后喊了一声，回头一看，竟是{b}。",
            f"“可算等着你了！”{b}从{stop}那边迎上来，笑得眼睛都眯成了一条缝。",
            f"“怎么才来？”{b}站在一棵{tree}底下，手里还拎着一份刚买的{snack}，“我在这儿等了快{minutes}分钟了！”",
        ))
        yield pick((
            f"“{b}，您怎么来了？”{a}又惊又喜，“上回打电话，您还说要过几天才回来呢！”",
            f"“{b}，是您啊！”",
            f"{a}快步迎了上去：“路上耽搁了一会儿，让您久等了！咱们还是先去老街？”",
            f"“哎呀，早知道您来接我，我就搭头一班{vehicle}了！”{a}一边说，一边把背包往肩上提了提。",
        ))
    yield pick((
        f"拐过街角，{a}一眼就看见了{tree}下那块熟悉的木招牌，上头的金漆已经剥落了大半。",
        f"果然，没走多远，青砖铺就的老街便出现在眼前，街边卖{snack}的小摊前排起了长队，一直排到{stop}附近。",
        f"{place}还和从前一样，一到赶集的日子，卖鱼的、卖菜的、卖竹筐的，把一条老街挤得水泄不通。{a}生怕把背包里的录音机磕坏了，索性把它抱在怀里，侧着身子从人堆里挤了过去。",
        f"从{stop}到老街，这一段路，{a}足足走了{minutes}分钟。",
    ))


def visit(rng: Random, a: str, place: str, next_place: str) -> Iterator[str]:
    """One interview for a local history project. Keep the speakers and clues consistent."""
    pick = rng.choice
    b = pick(SURNAMES) + pick(SUFFIXES)
    site, paper, when, clue = pick(SITES), pick(PAPERS), pick(TIMES), pick(CLUES)
    sound, obj = pick(SOUNDS), pick(OBJECTS)
    time = pick("一早 天刚亮的时候 快到中午的时候 午后两点 傍晚时分 太阳快落山的时候".split())
    way = pick("沿着河岸 绕过菜市 穿过石拱桥下的小路 顺着旧电车的轨道 跟着送报的小伙子 从码头那边一路打听着".split())
    detail = pick("右下角 背面 左上角 边缘 空白处 正中间 折痕旁边".split())
    box = pick("牛皮纸袋 红木抽屉 旧信封 蓝布包 铁皮箱 旧相册 硬纸盒".split())
    hour = pick("三天 两个月 半年 一个多星期 十来天 小半个月 一年".split())
    # Details are used at most once per visit, including in the occasional very long paragraph.
    details = [
        f"窗外又响起了{sound}，一声远似一声，慢慢就听不清了。",
        f"桌上摆着个{obj}，底下压了张折成四折的晚报，露出来的正好是本地新闻那一版。",
        f"靠墙的架子上塞满了旧杂志，最上面那本叫《{next_place}往事》，书脊都磨白了。",
        f"在{place}，肯花工夫把这些老物件存下来的人，掰着指头也数得过来。",
        f"这事要是搁在{hour}以前，恐怕连{a}自己都没想到，还能有这么一趟意外的收获！",
        f"这家{site}的门脸不大，从里头往外看，倒是能把半条街的动静尽收眼底。",
        f"门外有人问去{next_place}怎么走，几个乘凉的老人各指了个方向，争了半天也没个准话。",
        f"为了编好这本地方志，{a}跑了大半个县，光是随身带的采访本就用掉了{rng.randint(3, 9)}本。",
        f"谁能想到，当初在{place}随口一问的事，竟会牵出这么多旧闻来？",
        f"墙上的挂历停在{pick('三 四 五 六 七 八 九 十'.split())}月，纸角让风吹得一翘一翘的。",
        f"有关{when}的那段往事，县里的档案馆也只留了寥寥几行字，查起来着实不容易。",
        f"从前{place}通往外头只有一条路，后来才修了桥，这又是多少年前的事了呢？",
        f"镇上人说起{b}，都说这人好记性，几十年前的事也能讲得有鼻子有眼。",
        "若是错过了这次机会，下回再来，还不晓得要等到什么时候呢……",
    ]
    rng.shuffle(details)

    def tell(core: str) -> str:
        goal = length_goal(rng, False)
        while details and len(core) + len(details[-1]) // 2 <= goal:
            core += details.pop()
        return core

    def speech(who: str, words: str, more: str, action: str, verb: str) -> str:
        goal = length_goal(rng, True)
        if goal <= len(words) + 4:
            return f"“{words}”"
        mode = rng.randrange(10)
        if goal < len(words) + len(more) // 2 + len(action):
            line = f"“{words}”{who}{action}。"
        elif mode < 3:
            line = f"{who}{action}，{verb}道：“{words}{more}”"
        elif mode < 5:
            line = f"“{words}”{who}{action}，接着说：“{more}”"
        elif mode == 5:
            line = f"“{words}{more}”"
        else:
            line = f"“{words}{more}”{who}{action}。"
        while details and len(line) + len(details[-1]) // 2 <= goal:
            line += details.pop()
        return line

    def gesture() -> str:
        return pick((
            "伸出两只手，隔空比了比大小", "端起茶杯，轻轻吹了吹浮在上面的茶叶",
            f"往{obj}那边看了一眼", "往前凑了凑，仔细端详着对方的神情", "停了一下，像是在斟酌用词",
            "若有所思地点了点头", "说到这儿，忍不住笑了起来", "抬眼看了看窗外", "想了想，伸手指了指街对面",
            "见对方有些迟疑，便放慢了语速", "把椅子往桌边挪了挪", "伸出手指，在桌面上轻轻敲了两下",
        ))

    yield tell(pick((
        f"{time}，{a}{way}，总算在{site}找到了{b}。",
        f"为了见上{b}一面，{a}特地赶到{place}，在{site}门口等了好一阵子。",
        f"{a}没料到，在{place}认出自己的，竟是{site}的{b}！",
        f"{a}刚从{site}门前经过，就听见{b}在背后喊自己的名字。",
        f"{place}的老街上，只有{site}还挂着当年的招牌，{b}就坐在门边。",
        f"按约定，{a}要先去一趟{site}，把介绍信交给{b}。",
    )))
    if rng.random() < .55:
        yield tell(pick((
            f"寒暄了几句，{a}便把来意说了。",
            f"听说是为{paper}来的，{b}一下子来了精神！",
            f"一提起{when}的事，{b}就笑了。",
            f"两人在{site}里找了个安静的角落，坐下来慢慢谈。",
        )))

    q, extra, answer, explanation = pick((
        (f"您还留着那张{paper}吗？", f"我跑了{hour}，问遍了{place}的老住户，大家都让我来找您！",
         "留着呢！", f"搬了好几回家，别的都丢得差不多了，唯独这张{paper}，我一直收在{box}里。"),
        (f"您还记得{when}的事吧？", f"听说当时有人带了张{paper}来，我想打听打听……",
         "怎么会不记得！", f"那天也是巧了，我刚从{next_place}回来，一进门就瞧见桌上摆着那张{paper}。"),
        (f"这张{paper}是从哪儿找着的？", f"刚才一路过来，我还在想，{place}到底藏了多少宝贝啊！",
         f"就在{site}里啊！", f"上回收拾屋子，从柜子后头翻出个{box}，打开一瞧，可不就是它么！"),
        (f"能借我看看那张{paper}吗？", f"上次在{next_place}见过一张翻印的，可惜字都糊了，实在看不清。",
         "这有什么难的！", f"就知道你惦记着这事，我特意把它从{box}里找了出来，连上头的灰都掸干净了。"),
    ))
    yield speech(a, q, extra, gesture(), "问")
    yield speech(b, answer, explanation, gesture(), "笑着说")
    yield tell(pick((
        f"等{b}把{paper}摊开，{a}才瞧见，{detail}竟有{clue}！",
        f"纸已经泛黄了，{a}小心地把那张{paper}移到亮处，{detail}隐约露出{clue}。",
        f"果然有{clue}，就在{paper}的{detail}，不仔细看还真发现不了。",
        f"{a}的目光落在{paper}上，{detail}的{clue}，怎么看都有点眼熟。",
    )))
    if rng.random() < .65:
        yield tell(pick((
            f"{next_place}那边，也有过类似的记号。",
            f"{a}赶紧翻开采访本，往前翻了好几页，这才找到了{hour}前做的记录。",
            f"奇怪，这张{paper}上的记号怎么偏偏在{detail}呢？",
            f"这下，{a}可有点犯难了。",
            f"对了，还有{when}拍的那卷底片！",
        )))
    if rng.random() < .72:
        q, extra, answer, explanation = pick((
            ("这是谁留下的？", f"我在{next_place}见过差不多的记号，难道是同一个人？",
             "这可不好说……", f"打从{when}起，这东西就经了好几个人的手，你得再找人问问。"),
            ("您看这儿！", f"要是把这张{paper}翻过来，对着光一照，是不是就清楚多了？",
             "还真是！", "亏我留了这么久，天天在眼皮子底下，愣是没看出这点名堂来！"),
            ("我能拍下来吗？", f"回去好跟馆里存的那份对一对，说不定还能认出{when}来过的人。",
             "拍吧，拍吧！", f"记得也给我洗一张出来，等{next_place}那几个老伙计来了，我好拿给他们看。"),
            ("您再仔细想想……", f"当年从{place}到{next_place}，是不是还有一班夜船？",
             "有啊！", f"那时候一到晚上，大伙儿听见汽笛响，就知道是往{next_place}去的船开了。"),
        ))
        yield speech(a, q, extra, gesture(), "低声说")
        yield speech(b, answer, explanation, gesture(), "答")
    if rng.random() < .72:
        yield tell(pick((f"{a}提笔记下了日期。", f"{b}会心地笑了。", f"{place}的街头又传来了{sound}。")))
    departure = pick((
        f"临走时，{a}把那张{paper}交还给了{b}，又把自己的联系方式写在了便签上。",
        f"从{site}出来，{a}在下一个要去的地名底下画了个圈。",
        f"{a}收好采访本，跟{b}道了谢，沿着来时的路慢慢往回走。",
        f"直到{a}走出老远，回过头去，还能看见{b}站在{site}门口挥手。",
        f"离开{place}的时候，{a}的笔记本上又多了好几页密密麻麻的小字。",
    ))
    ending = pick((
        f"下一站是{next_place}，好在末班车还没开，正好赶得上。",
        f"有关{when}的疑问，总算有了些眉目。",
        f"若能在{next_place}找到另一张{paper}，说不定还能把事情的始末拼凑出来。",
        f"风里传来{sound}，像是给这趟{place}之行画上了句号。",
        f"那{clue}究竟意味着什么？{a}想了一路，直到回到住处，才猛然想起还有个人能解开这个谜团！",
    ))
    yield departure + (ending if rng.random() < .72 else "")


# A complete ending for any remaining budget of at least four characters.
ENDINGS = ("风停了。", "天放晴了。", "街上静了。", "街上安静了。", "天色渐渐暗了。", "巷口亮起了灯。")
PREFIXES = ("", "这时，", "没多久，", "过了一会儿，", "又过了一阵子，", "不知过了多久，")


def paragraphs(seed: str, count: int) -> Iterator[str]:
    """Emit exactly count prose characters, without clipping a sentence or a quote."""
    if count < 4:
        raise ValueError("at least four characters required")
    rng = Random(f"{SEED}:{seed}")
    # Skip a paragraph that would leave fewer than four characters.
    for line in story(rng):
        if len(line) == count or len(line) <= count - 4:
            yield line
            count -= len(line)
            if count == 0:
                return
        elif count <= 23:
            if count > 12:
                # Leave 4–12 characters for the last complete sentence.
                options = ("远处传来一阵钟声。", "一辆车从街口驶过。", "天边掠过几只飞鸟。", "街角传来一阵清脆的笑声。")
                line = rng.choice([s for s in options if 4 <= count - len(s) <= 12])
                yield line
                count -= len(line)
            yield rng.choice([p + e for p in PREFIXES for e in ENDINGS if len(p + e) == count])
            return


def story(rng: Random) -> Iterator[str]:
    while True:
        a = rng.choice(SURNAMES) + rng.choice(NAMES)
        route = rng.sample(PLACES, rng.randint(3, 6))
        for place, next_place in pairwise(route):
            if rng.random() < .76:
                yield from journey(rng, a, place)
            yield from visit(rng, a, place, next_place)
