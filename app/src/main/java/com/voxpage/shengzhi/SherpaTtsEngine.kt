package com.voxpage.shengzhi

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class SherpaSpeakerProfile(
    val sid: Int,
    val gender: String,
    val f0: Float,
    val style: String
)

data class SherpaModelManifest(
    val subdir: String,
    val modelType: String,
    val modelId: String,
    val displayName: String,
    val modelFile: String,
    val vocoderFile: String,
    val voicesFile: String,
    val tokensFile: String,
    val lexiconFiles: String,
    val dataDir: String,
    val dictDir: String,
    val ruleFsts: String,
    val ruleFars: String,
    val speakers: List<String>,
    val speakerProfiles: List<SherpaSpeakerProfile> = emptyList()
)

data class SherpaSpeakerOption(
    val displayName: String,
    val sid: Int,
    val isFemale: Boolean,
    val isMale: Boolean,
    val isMultiRole: Boolean = false
)

data class SherpaGeneratedAudio(
    val samples: FloatArray,
    val sampleRate: Int
)

class SherpaTtsEngine(private val context: Context) {

    companion object {
        private const val ASSET_ROOT = "sherpa_tts_model"
        private const val CATALOG_NAME = "models_catalog.json"
        private const val LEGACY_MANIFEST_NAME = "model_manifest.json"
        private const val MARKER_NAME = ".extract_ok"
        private const val MAX_CACHE_ENTRIES = 24

        // Exact-tone common Mandarin homophones used ONLY if a rare/classical character is missing (OOV)
        // from the active model's lexicon.txt — prevents OOV skipping or wrong-tone fallback!
        private val CLASSICAL_OOV_HOMOPHONES: Map<Char, Char> = mapOf(
            '霁' to '季',  // jì
            '鹜' to '雾',  // wù
            '怆' to '创',  // chuàng
            '涕' to '替',  // tì
            '皎' to '绞',  // jiǎo
            '俨' to '演',  // yǎn
            '骖' to '参',  // cān
            '騑' to '非',  // fēi
            '潦' to '老',  // lǎo
            '窈' to '咬',  // yǎo
            '窕' to '跳',  // tiǎo (tone-safe fallback)
            '焉' to '烟',  // yān
            '渚' to '煮',  // zhǔ
            '霓' to '泥',  // ní
            '潋' to '练',  // liàn
            '滟' to '艳',  // yàn
            '淼' to '秒',  // miǎo
            '曦' to '西',  // xī
            '岚' to '蓝',  // lán
            '飒' to '萨',  // sà
            '袅' to '鸟',  // niǎo
            '簌' to '素',  // sù
            '潸' to '山',  // shān
            '嗟' to '接',  // jiē
            '惘' to '网',  // wǎng
            '怅' to '唱',  // chàng
            '凛' to '林',  // lǐn
            '洌' to '列',  // liè
            '澄' to '成',  // chéng
            '寥' to '辽',  // liáo
            '廓' to '阔',  // kuò
            '瀚' to '汉',  // hàn
            '穹' to '穷',  // qióng
            '隅' to '于',  // yú
            '袂' to '妹',  // mèi
            '襟' to '今',  // jīn
            '轩' to '宣',  // xuān
            '槛' to '见',  // jiàn
            '樽' to '尊',  // zūn
            '觞' to '商',  // shāng
            '笙' to '生',  // shēng
            '箫' to '消',  // xiāo
            '棹' to '照',  // zhào
            '楫' to '集',  // jí
            '汀' to '厅',  // tīng
            '荻' to '敌',  // dí
            '蓼' to '了',  // liǎo
            '绮' to '起',  // qǐ
            '黛' to '带',  // dài
            '眸' to '谋',  // móu
            '畔' to '盼',  // pàn
            '阡' to '千',  // qiān
            '陌' to '莫'   // mò
        )

        // Exact-pinyin & exact-tone Mandarin polyphone disambiguation (engine input only, never alters editor text)
        private val CONTEXT_POLYPHONES: List<Pair<String, String>> = listOf(
            // 古诗词与高频易错字
            "纤尘" to "仙尘",
            "举酒属客" to "举酒嘱客",
            "衰" to "摔",
            "参差" to "岑呲",
            "从容" to "匆容",
            "埋怨" to "蛮怨",
            "游说" to "游税",
            "似的" to "是的",
            "刹那" to "岔那",
            "刹车" to "杀车",
            "奇数" to "基数",
            "颤栗" to "战栗",
            "水波不兴" to "水波不星",
            "浑身解数" to "浑身界数",
            // 处 (chù -> 触)
            "何处" to "何触", "到处" to "到触", "处处" to "触触", "深处" to "深触",
            "远处" to "远触", "近处" to "近触", "高处" to "高触", "低处" to "低触",
            "四处" to "四触", "去处" to "去触", "住处" to "住触", "好处" to "好触",
            "短处" to "短触", "用处" to "用触", "益处" to "益触", "害处" to "害触",
            "妙处" to "妙触", "痛处" to "痛触", "暗处" to "暗触", "明处" to "明触",
            "此处" to "此触", "彼处" to "彼触", "别处" to "别触", "各处" to "各触",
            "随处" to "随触", "无处" to "无触", "恰到好处" to "恰到好触",
            // 长 (cháng -> 常; zhǎng -> 掌)
            "长天" to "常天", "长河" to "常河", "长空" to "常空", "长夜" to "常夜",
            "长风" to "常风", "长叹" to "常叹", "长久" to "常久", "长远" to "常远",
            "长街" to "常街", "长廊" to "常廊", "长路" to "常路", "长城" to "常城",
            "长江" to "常江", "长处" to "常触", "长生" to "常生", "长存" to "常存",
            "长大" to "掌大", "成长" to "成掌", "生长" to "生掌", "长辈" to "掌辈",
            "长老" to "掌老", "家长" to "家掌", "校长" to "校掌", "院长" to "院掌",
            "班长" to "班掌", "队长" to "队掌", "组长" to "组掌", "部长" to "部掌",
            "县长" to "县掌", "市长" to "市掌", "省长" to "省掌", "村长" to "村掌",
            "师长" to "师掌", "团长" to "团掌", "首长" to "首掌", "年长" to "年掌",
            // 重 (chóng -> 崇)
            "重新" to "崇新", "重复" to "崇复", "重叠" to "崇叠", "重逢" to "崇逢",
            "重聚" to "崇聚", "重演" to "崇演", "重建" to "崇建", "重来" to "崇来",
            "重返" to "崇返", "重现" to "崇现", "重温" to "崇温", "重阳" to "崇阳",
            "重霄" to "崇霄", "重山" to "崇山", "重重" to "崇崇", "双重" to "双崇",
            "三重" to "三崇", "多重" to "多崇", "千重" to "千崇", "万重" to "万崇",
            // 朝 (cháo -> 潮; zhāo -> 招)
            "朝代" to "潮代", "唐朝" to "唐潮", "宋朝" to "宋潮", "明朝" to "明潮",
            "清朝" to "清潮", "汉朝" to "汉潮", "元朝" to "元潮", "王朝" to "王潮",
            "朝廷" to "潮廷", "朝臣" to "潮臣", "朝见" to "潮见", "朝拜" to "潮拜",
            "朝圣" to "潮圣", "朝着" to "潮着", "朝向" to "潮向", "朝前" to "潮前",
            "朝后" to "潮后", "朝东" to "潮东", "朝西" to "潮西", "朝南" to "潮南",
            "朝北" to "潮北", "朝阳" to "招阳", "朝霞" to "招霞", "朝露" to "招露",
            "朝气" to "招气", "朝夕" to "招夕", "朝暮" to "招暮", "今朝" to "今招",
            "一朝" to "一招", "朝思暮想" to "招思暮想",
            // 乐 (yuè -> 月)
            "音乐" to "音月", "乐器" to "月器", "乐曲" to "月曲", "乐队" to "月队",
            "乐团" to "月团", "乐章" to "月章", "乐谱" to "月谱", "声乐" to "声月",
            "民乐" to "民月", "器乐" to "器月", "交响乐" to "交响月", "奏乐" to "奏月",
            "配乐" to "配月", "礼乐" to "礼月", "古乐" to "古月", "雅乐" to "雅月",
            "弦乐" to "弦月", "管乐" to "管月", "鼓乐" to "鼓月",
            // 行 (háng -> 航)
            "银行" to "银航", "行业" to "航业", "行情" to "航情", "行家" to "航家",
            "外行" to "外航", "内行" to "内航", "行列" to "航列", "排行" to "排航",
            "五行" to "五航", "换行" to "换航", "字里行间" to "字里航间",
            // 还 (huán -> 环; hái -> 孩)
            "归还" to "归环", "偿还" to "偿环", "还钱" to "环钱", "还债" to "环债",
            "还手" to "环手", "还击" to "环击", "还礼" to "环礼", "还愿" to "环愿",
            "还乡" to "环乡", "生还" to "生环", "返还" to "返环",
            "还有" to "孩有", "还是" to "孩是", "还没" to "孩没", "还不" to "孩不",
            "还要" to "孩要", "还能" to "孩能", "还会" to "孩会", "还好" to "孩好",
            "还算" to "孩算", "还在" to "孩在", "还真" to "孩真", "还行" to "孩行",
            // 少 (shào -> 哨)
            "少年" to "哨年", "少女" to "哨女", "少爷" to "哨爷", "少妇" to "哨妇",
            "少校" to "哨校", "少将" to "哨将", "少帅" to "哨帅", "少主" to "哨主",
            "少侠" to "哨侠", "老少" to "老哨", "年少" to "年哨",
            // 数 (shǔ -> 暑)
            "数落" to "暑落", "数不清" to "暑不清", "数一数" to "暑一暑",
            "屈指可数" to "屈指可暑", "不可胜数" to "不可胜暑", "历历可数" to "历历可暑",
            // 觉 (jiào -> 叫)
            "睡觉" to "睡叫", "午觉" to "午叫", "懒觉" to "懒叫", "一觉" to "一叫",
            // 藏 (zàng -> 葬)
            "宝藏" to "宝葬", "西藏" to "西葬", "藏族" to "葬族", "藏语" to "葬语",
            "藏区" to "葬区", "矿藏" to "矿葬",
            // 参 (shēn -> 申) & 差 (chāi -> 拆)
            "人参" to "人申", "海参" to "海申", "党参" to "党申", "西洋参" to "西洋申",
            "出差" to "出拆", "差事" to "拆事", "差遣" to "拆遣", "钦差" to "钦拆",
            "鬼使神差" to "鬼使神拆",
            // 薄/泊 (bó -> 博; pō -> 坡)
            "薄弱" to "博弱", "单薄" to "单博", "刻薄" to "刻博", "轻薄" to "轻博",
            "微薄" to "微博", "菲薄" to "菲博", "淡薄" to "淡博", "浅薄" to "浅博",
            "薄暮" to "博暮", "薄命" to "博命", "薄情" to "博情",
            "停泊" to "停博", "漂泊" to "漂博", "淡泊" to "淡博", "泊车" to "博车",
            "泊船" to "博船", "夜泊" to "夜博", "湖泊" to "湖坡", "血泊" to "血坡",
            "水泊" to "水坡",
            // 宿 (sù -> 素; xiǔ -> 朽; xiù -> 秀)
            "住宿" to "住素", "宿舍" to "素舍", "寄宿" to "寄素", "留宿" to "留素",
            "露宿" to "路素", "宿命" to "素命", "宿敌" to "素敌", "归宿" to "归素",
            "一宿" to "一朽", "整宿" to "整朽", "半宿" to "半朽", "星宿" to "星秀",
            // 露 (lòu -> 漏; lù -> 路)
            "露面" to "漏面", "露头" to "漏头", "露脸" to "漏脸", "露马脚" to "漏马脚",
            "露馅" to "漏馅", "露一手" to "漏一手",
            "白露" to "白路", "雨露" to "雨路", "甘露" to "甘路", "露水" to "路水",
            "露珠" to "路珠", "暴露" to "暴路", "透露" to "透路", "流露" to "流路",
            "显露" to "显路", "展露" to "展路", "泄露" to "泄路", "揭露" to "揭路",
            "披露" to "披路", "表露" to "表路", "裸露" to "裸路", "露天" to "路天",
            // 弹 (tán -> 谈; dàn -> 但)
            "弹琴" to "谈琴", "弹奏" to "谈奏", "弹唱" to "谈唱", "弹指" to "谈指",
            "弹跳" to "谈跳", "弹性" to "谈性", "弹簧" to "谈簧", "反弹" to "反谈",
            "动弹" to "动谈", "子弹" to "子但", "炸弹" to "炸但", "炮弹" to "炮但",
            "导弹" to "导但", "核弹" to "核但", "弹药" to "但药", "中弹" to "中但",
            // 调 (diào -> 掉; tiáo -> 条)
            "调查" to "掉查", "调动" to "掉动", "调遣" to "掉遣", "调配" to "掉配",
            "调度" to "掉度", "调离" to "掉离", "调任" to "掉任", "调换" to "掉换",
            "调头" to "掉头", "语调" to "语掉", "声调" to "声掉", "音调" to "音掉",
            "曲调" to "取掉", "腔调" to "腔掉", "格调" to "格掉", "基调" to "基掉",
            "低调" to "低掉", "高调" to "高掉", "单调" to "单掉", "步调" to "步掉",
            "论调" to "论掉", "跑调" to "跑掉", "走调" to "走掉", "定调" to "定掉",
            "调节" to "条节", "调整" to "条整", "调理" to "条理", "调养" to "条养",
            "调和" to "条和", "调解" to "条解", "调停" to "条停", "调侃" to "条侃",
            "调皮" to "条皮", "调味" to "条味", "调料" to "条料", "调色" to "条色",
            "调音" to "条音", "空调" to "空条", "烹调" to "烹条", "风调雨顺" to "风条雨顺",
            // 传/降/系/都/率/省/兴/咽/背/禁/应/间/当/给/量/冠/奔/劲/解/校/载/好/看/空/角/曲/假/鲜/供/只/没/分/切/称/相
            "传记" to "赚记", "自传" to "自赚", "列传" to "列赚", "外传" to "外赚",
            "小传" to "小赚", "评传" to "评赚", "水浒传" to "水浒赚",
            "投降" to "投祥", "降服" to "祥服", "降伏" to "祥伏", "招降" to "招祥",
            "系鞋带" to "季鞋带", "系扣" to "季扣", "系紧" to "季紧", "系好" to "季好",
            "首都" to "首督", "都市" to "督市", "古都" to "古督", "帝都" to "帝督",
            "国都" to "国督", "仙都" to "仙督", "京都" to "京督", "成都" to "成督",
            "都城" to "督城", "迁都" to "迁督", "建都" to "建督", "定都" to "定督",
            "都是" to "兜是", "都有" to "兜有", "都要" to "兜要", "都能" to "兜能",
            "都好" to "兜好", "都在" to "兜在", "都不" to "兜不", "都没" to "兜没",
            "全都" to "全兜", "大都" to "大兜", "大家都" to "大家兜",
            "效率" to "效绿", "概率" to "概绿", "频率" to "频绿", "速率" to "速绿",
            "功率" to "功绿", "汇率" to "汇绿", "利率" to "利绿", "税率" to "税绿",
            "比率" to "比绿", "成功率" to "成功绿", "命中率" to "命中绿", "增长率" to "增长绿",
            "准确率" to "准确绿", "分辨率" to "分辨绿", "刷新率" to "刷新绿",
            "采样率" to "采样绿", "比特率" to "比特绿",
            "率领" to "帅领", "率先" to "帅先", "率真" to "帅真", "率直" to "帅直",
            "坦率" to "坦帅", "直率" to "直帅", "轻率" to "轻帅", "草率" to "草帅",
            "表率" to "表帅", "统率" to "统帅",
            "反省" to "反醒", "自省" to "自醒", "省悟" to "醒悟", "省察" to "醒察",
            "省亲" to "醒亲", "深省" to "深醒", "不省人事" to "不醒人事",
            "高兴" to "高姓", "兴趣" to "姓趣", "兴致" to "姓致", "兴头" to "姓头",
            "扫兴" to "扫姓", "助兴" to "助姓", "尽兴" to "尽姓", "即兴" to "即姓",
            "雅兴" to "雅姓", "诗兴" to "诗姓", "酒兴" to "酒姓", "乘兴" to "乘姓",
            "败兴" to "败姓", "兴冲冲" to "姓冲冲", "兴高采烈" to "姓高采烈",
            "兴奋" to "星奋", "兴盛" to "星盛", "兴旺" to "星旺", "兴隆" to "星隆",
            "兴起" to "星起", "复兴" to "复星", "振兴" to "振星", "新兴" to "新星",
            "哽咽" to "哽夜", "呜咽" to "呜夜", "幽咽" to "幽夜", "悲咽" to "悲夜",
            "咽喉" to "烟喉", "咽炎" to "烟炎", "吞咽" to "吞燕", "下咽" to "下燕",
            "狼吞虎咽" to "狼吞虎燕", "细嚼慢咽" to "细嚼慢燕",
            "背负" to "杯负", "背包" to "杯包", "背囊" to "杯囊", "背黑锅" to "杯黑锅",
            "不禁" to "不金", "情不自禁" to "情不自金", "禁不住" to "金不住",
            "禁得住" to "金得住", "弱不禁风" to "弱不金风",
            "应该" to "英该", "应当" to "英当", "应有" to "英有", "应得" to "英得",
            "答应" to "答硬", "回应" to "回硬", "响应" to "响硬", "适应" to "适硬",
            "应对" to "硬对", "应付" to "硬付", "应急" to "硬急", "应用" to "硬用",
            "应战" to "硬战", "应聘" to "硬聘", "应试" to "硬试", "应酬" to "硬酬",
            "应景" to "硬景", "应验" to "硬验", "应声" to "硬声", "呼应" to "呼硬",
            "照应" to "照硬", "反应" to "反硬", "感应" to "感硬", "效应" to "效硬",
            "供应" to "工硬", "接应" to "接硬", "报应" to "报硬", "一呼百应" to "一呼百硬",
            "间隔" to "见隔", "间接" to "见接", "间断" to "见断", "间歇" to "见歇",
            "间谍" to "见谍", "反间" to "反见", "离间" to "离见", "相间" to "相见",
            "亲密无间" to "亲密无见", "挑拨离间" to "挑拨离见",
            "恰当" to "恰档", "适当" to "适档", "妥当" to "妥档", "稳当" to "稳档",
            "正当" to "正档", "得当" to "得档", "不当" to "不档", "上当" to "上档",
            "当铺" to "档铺", "典当" to "典档", "当作" to "档作", "当成" to "档成",
            "当做" to "档做",
            "供给" to "工己", "自给自足" to "自己自足", "补给" to "补己", "配给" to "配己",
            "给养" to "己养", "给予" to "己予",
            "测量" to "测良", "丈量" to "丈良", "衡量" to "衡良", "估量" to "估良",
            "思量" to "思良", "考量" to "考良", "商量" to "商良", "量身高" to "良身高",
            "量体温" to "良体温", "量血压" to "良血压", "量力而行" to "良力而行",
            "冠军" to "贯军", "夺冠" to "夺贯", "冠亚军" to "贯亚军", "弱冠" to "弱贯",
            "冠绝" to "贯绝", "皇冠" to "皇官", "王冠" to "王官", "桂冠" to "桂官",
            "花冠" to "花官", "鸡冠" to "鸡官", "树冠" to "树官", "衣冠" to "衣官",
            "怒发冲冠" to "怒发冲官", "张冠李戴" to "张官李戴", "冠冕堂皇" to "官冕堂皇",
            "投奔" to "投笨", "直奔" to "直笨", "奔头" to "笨头",
            "劲敌" to "静敌", "强劲" to "强静", "苍劲" to "苍静", "刚劲" to "刚静",
            "雄劲" to "雄静", "疾风知劲草" to "疾风知静草",
            "使劲" to "使进", "用劲" to "用进", "费劲" to "费进", "起劲" to "起进",
            "带劲" to "带进", "来劲" to "来进", "没劲" to "没进", "干劲" to "干进",
            "冲劲" to "冲进", "韧劲" to "韧进", "对劲" to "对进", "差劲" to "差进",
            "有劲" to "有进", "劲头" to "进头",
            "押解" to "押界", "解送" to "界送",
            "校对" to "叫对", "校正" to "叫正", "校勘" to "叫勘", "校订" to "叫订",
            "校准" to "叫准", "校验" to "叫验",
            "一年半载" to "一年半宰", "千载难逢" to "千宰难逢", "三年五载" to "三年五宰",
            "千载一时" to "千宰一时", "万载" to "万宰",
            "记载" to "记再", "登载" to "登再", "刊载" to "刊再", "连载" to "连再",
            "转载" to "转再", "下载" to "下再", "装载" to "装再", "满载" to "满再",
            "运载" to "运再", "负载" to "负再", "承载" to "承再", "搭载" to "搭再",
            "超载" to "超再", "重载" to "重再", "车载" to "车再", "载体" to "再体",
            "载歌载舞" to "再歌再舞", "怨声载道" to "怨声再道",
            "爱好" to "爱号", "喜好" to "喜号", "嗜好" to "嗜号", "好奇" to "号奇",
            "好学" to "号学", "好客" to "号客", "好战" to "号战", "好胜" to "号胜",
            "好强" to "号强", "好斗" to "号斗", "好高骛远" to "号高雾远", "好逸恶劳" to "号逸恶劳",
            "好大喜功" to "号大喜功", "好为人师" to "号为人师", "叶公好龙" to "叶公号龙",
            "看守" to "刊守", "看管" to "刊管", "看护" to "刊护", "看门" to "刊门",
            "看家" to "刊家", "看押" to "刊押",
            "空闲" to "控闲", "空余" to "控余", "空隙" to "控隙", "空缺" to "控缺",
            "空地" to "控地", "空位" to "控位", "空房" to "控房", "有空" to "有控",
            "没空" to "没控", "抽空" to "抽控",
            "角色" to "决色", "主角" to "主决", "配角" to "配决", "名角" to "名决",
            "口角" to "口决", "角逐" to "决逐", "角力" to "决力", "钩心斗角" to "钩心斗决",
            "歌曲" to "歌取", "曲子" to "取子", "曲谱" to "取谱", "曲目" to "取目",
            "曲艺" to "取艺", "戏曲" to "戏取", "小曲" to "小取", "名曲" to "名取",
            "金曲" to "金取", "序曲" to "序取", "插曲" to "插取", "主题曲" to "主题取",
            "进行曲" to "进行取", "交响曲" to "交响取", "狂想曲" to "狂想取", "摇篮曲" to "摇篮取",
            "作曲" to "作取", "编曲" to "编取", "谱曲" to "谱取", "词曲" to "词取",
            "一曲" to "一取",
            "假期" to "价期", "假日" to "价日", "放假" to "放价", "请假" to "请价",
            "休假" to "休价", "暑假" to "暑价", "寒假" to "寒价", "年假" to "年价",
            "病假" to "病价", "事假" to "事价", "婚假" to "婚价", "产假" to "产价",
            "长假" to "常价", "节假日" to "节价日", "度假" to "度价",
            "鲜为人知" to "显为人知", "鲜见" to "显见", "鲜有" to "显有", "寡廉鲜耻" to "寡廉显耻",
            "提供" to "提工", "供求" to "工求", "供需" to "工需", "供暖" to "工暖",
            "供电" to "工电", "供水" to "工水", "供气" to "工气", "供货" to "工货",
            "供奉" to "共奉", "供养" to "共养", "供品" to "共品", "上供" to "上共",
            "口供" to "口共", "招供" to "招共", "逼供" to "逼共", "翻供" to "翻共",
            "供词" to "共词", "供认" to "共认",
            "一只" to "一之", "两只" to "两之", "三只" to "三之", "几只" to "几之",
            "每只" to "每之", "单只" to "单之", "船只" to "船之", "只身" to "之身",
            "只言片语" to "之言片语", "只字不提" to "之字不提", "形单影只" to "形单影之",
            "只有" to "纸有", "只是" to "纸是", "只要" to "纸要", "只能" to "纸能",
            "只会" to "纸会", "只好" to "纸好", "只管" to "纸管", "只顾" to "纸顾",
            "只怕" to "纸怕", "只见" to "纸见", "只听" to "纸听", "只觉" to "纸觉",
            "只得" to "纸得", "只剩" to "纸剩", "只因" to "纸因", "只为" to "纸为",
            "只求" to "纸求", "只愿" to "纸愿", "只恨" to "纸恨", "不只" to "不纸",
            "淹没" to "淹莫", "沉没" to "沉莫", "埋没" to "埋莫", "吞没" to "吞莫",
            "没落" to "莫落", "没收" to "莫收", "出没" to "出莫", "隐没" to "隐莫",
            "覆没" to "覆莫", "全军覆没" to "全军覆莫", "神出鬼没" to "神出鬼莫",
            "分量" to "份量", "分外" to "份外", "分内" to "份内", "成分" to "成份",
            "水分" to "水份", "养分" to "养份", "盐分" to "盐份", "糖分" to "糖份",
            "缘分" to "缘份", "情分" to "情份", "福分" to "福份", "本分" to "本份",
            "安分" to "安份", "过分" to "过份", "天分" to "天份", "名分" to "名份",
            "身份" to "身份", "处分" to "处份", "恰如其分" to "恰如其份",
            "一切" to "一窃", "切记" to "窃记", "切忌" to "窃忌", "切实" to "窃实",
            "切身" to "窃身", "切合" to "窃合", "切中" to "窃中", "切题" to "窃题",
            "切磋" to "窃磋", "亲切" to "亲窃", "密切" to "密窃", "迫切" to "迫窃",
            "急切" to "急窃", "热切" to "热窃", "关切" to "关窃", "恳切" to "恳窃",
            "殷切" to "殷窃", "悲切" to "悲窃", "凄切" to "凄窃", "贴切" to "贴窃",
            "确切" to "确窃", "深切" to "深窃", "真切" to "真窃", "切莫" to "窃莫",
            "切勿" to "窃勿", "切不可" to "窃不可",
            "称职" to "趁职", "称心" to "趁心", "相称" to "相趁", "对称" to "对趁",
            "匀称" to "匀趁", "盛饭" to "成饭", "盛水" to "成水", "盛汤" to "成汤",
            "盛满" to "成满", "创伤" to "窗伤", "重创" to "重窗",
            "宰相" to "宰向", "丞相" to "丞向", "首相" to "首向", "相貌" to "向貌",
            "长相" to "掌向", "照相" to "照向", "相机" to "向机", "相片" to "向片",
            "真相" to "真向", "面相" to "面向", "吃相" to "吃向", "亮相" to "亮向",
            "识相" to "识向", "变相" to "变向"
        )
    }

    @Volatile
    private var nativeTts: Any? = null

    @Volatile
    var isReady: Boolean = false
        private set

    var availableModels: List<SherpaModelManifest> = emptyList()
        private set

    var activeManifest: SherpaModelManifest? = null
        private set

    var sampleRate: Int = 22050
        private set

    var numSpeakers: Int = 1
        private set

    var speakerOptions: List<SherpaSpeakerOption> = emptyList()
        private set

    var defaultNarratorSid: Int = 0
        private set
    var defaultFemaleSid: Int = 0
        private set
    var defaultMaleSid: Int = 0
        private set

    private var knownLexiconChars: Set<Char> = emptySet()
    @Volatile
    private var lexiconLoaded: Boolean = false
    private var activeModelDir: File? = null
    private val genLock = Any()
    private val audioCache = object : LinkedHashMap<String, SherpaGeneratedAudio>(MAX_CACHE_ENTRIES + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SherpaGeneratedAudio>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    fun discoverBundledModels(): List<SherpaModelManifest> {
        val list = mutableListOf<SherpaModelManifest>()
        try {
            val entries = context.assets.list(ASSET_ROOT) ?: emptyArray()
            if (entries.contains(CATALOG_NAME)) {
                val jsonText = context.assets.open("$ASSET_ROOT/$CATALOG_NAME")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(jsonText)
                val arr = root.optJSONArray("models")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        list.add(parseManifest(arr.getJSONObject(i)))
                    }
                }
            } else if (entries.contains(LEGACY_MANIFEST_NAME)) {
                val jsonText = context.assets.open("$ASSET_ROOT/$LEGACY_MANIFEST_NAME")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                list.add(parseManifest(JSONObject(jsonText)))
            }
        } catch (_: Exception) {}
        availableModels = list
        return list
    }

    fun isBundledModelPresent(): Boolean {
        return discoverBundledModels().isNotEmpty()
    }

    fun loadModel(modelId: String?, onProgress: (String) -> Unit): Result<SherpaModelManifest> {
        return try {
            val catalog = if (availableModels.isEmpty()) discoverBundledModels() else availableModels
            if (catalog.isEmpty()) {
                return Result.failure(IllegalStateException("APK 内未找到离线神经网络模型"))
            }
            val chosen = if (!modelId.isNullOrBlank()) {
                catalog.firstOrNull { it.modelId == modelId } ?: catalog.first()
            } else {
                catalog.first()
            }

            // Skip reload if already active and ready
            if (isReady && activeManifest?.modelId == chosen.modelId && nativeTts != null) {
                return Result.success(chosen)
            }

            val assetSubPath = if (chosen.subdir.isNotBlank()) "$ASSET_ROOT/${chosen.subdir}" else ASSET_ROOT
            val targetDir = File(context.filesDir, "$ASSET_ROOT/${chosen.modelId}")
            val marker = File(targetDir, MARKER_NAME)

            if (!marker.exists()) {
                onProgress("首次使用正在解压「${chosen.displayName}」（纯离线，仅需几秒）…")
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.mkdirs()
                copyAssetDir(context.assets, assetSubPath, targetDir)
                marker.writeText("ok")
            }

            onProgress("正在快速加载神经网络模型…")
            val ttsInstance = createNativeOfflineTts(targetDir, chosen)

            synchronized(genLock) {
                releaseNativeLocked()
                nativeTts = ttsInstance
                audioCache.clear()
                knownLexiconChars = emptySet()
                lexiconLoaded = false
                activeModelDir = targetDir
            }

            activeManifest = chosen
            sampleRate = invokeIntMethod(ttsInstance, "sampleRate", 22050)
            numSpeakers = invokeIntMethod(ttsInstance, "numSpeakers", 1).coerceAtLeast(1)
            speakerOptions = buildSpeakerOptions(chosen, numSpeakers)
            pickDefaultRoleSids(speakerOptions)
            isReady = true

            // Run lexicon indexing & ONNX graph warm-up asynchronously so startup finishes immediately!
            val warmSid = speakerOptions.firstOrNull()?.sid ?: defaultMaleSid
            Thread {
                try {
                    val chars = loadKnownLexiconChars(targetDir, chosen)
                    synchronized(genLock) {
                        if (activeManifest?.modelId == chosen.modelId) {
                            knownLexiconChars = chars
                            lexiconLoaded = true
                        }
                    }
                    generateRawInternal("你好。", warmSid, 1.0f)
                } catch (_: Throwable) {}
            }.apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
                start()
            }

            Result.success(chosen)
        } catch (t: Throwable) {
            isReady = false
            Result.failure(t)
        }
    }

    fun generate(text: String, sid: Int, speed: Float): SherpaGeneratedAudio {
        val cleanText = normalizeTextForAccuratePronunciation(text)
        if (cleanText.isEmpty()) {
            return SherpaGeneratedAudio(FloatArray(0), sampleRate)
        }
        val safeSid = sid.coerceIn(0, (numSpeakers - 1).coerceAtLeast(0))
        val safeSpeed = speed.coerceIn(0.5f, 2.2f)
        val cacheKey = "${activeManifest?.modelId}|$safeSid|${"%.2f".format(safeSpeed)}|$cleanText"

        synchronized(genLock) {
            audioCache[cacheKey]?.let { return it }
        }

        val raw = generateRawInternal(cleanText, safeSid, safeSpeed)
        val enhanced = if (raw.samples.isNotEmpty()) {
            SherpaGeneratedAudio(
                samples = AudioPostProcessor.enhanceSpeech(raw.samples, raw.sampleRate),
                sampleRate = raw.sampleRate
            )
        } else {
            raw
        }

        if (cleanText.length <= 45 && enhanced.samples.isNotEmpty()) {
            synchronized(genLock) {
                audioCache[cacheKey] = enhanced
            }
        }
        return enhanced
    }

    private fun generateRawInternal(cleanText: String, safeSid: Int, safeSpeed: Float): SherpaGeneratedAudio {
        synchronized(genLock) {
            val inst = nativeTts ?: throw IllegalStateException("内置神经网络语音引擎尚未就绪")
            val genMethod = inst.javaClass.methods.firstOrNull { m ->
                m.name == "generate" &&
                    m.parameterTypes.size == 3 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    m.parameterTypes[2] == Float::class.javaPrimitiveType
            } ?: throw IllegalStateException("未找到 OfflineTts.generate(String, Int, Float) 方法")

            val audioObj = genMethod.invoke(inst, cleanText, safeSid, safeSpeed)
                ?: throw IllegalStateException("神经网络语音生成返回空结果")

            val samples = extractFloatArray(audioObj, "getSamples", "samples")
            val rate = extractInt(audioObj, "getSampleRate", "sampleRate", sampleRate)
            return SherpaGeneratedAudio(samples, rate)
        }
    }

    private fun ensureLexiconCharsLoaded(): Set<Char> {
        if (lexiconLoaded) return knownLexiconChars
        val dir = activeModelDir ?: return knownLexiconChars
        val man = activeManifest ?: return knownLexiconChars
        val chars = loadKnownLexiconChars(dir, man)
        synchronized(genLock) {
            if (activeManifest?.modelId == man.modelId) {
                knownLexiconChars = chars
                lexiconLoaded = true
            }
        }
        return chars
    }

    private fun normalizeTextForAccuratePronunciation(raw: String): String {
        var s = raw
            .replace(Regex("[\\u200B-\\u200F\\uFEFF\\u00AD]"), "")
            .replace('\u3000', ' ')
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[ \\t]+"), " ")
            .trim()
        if (s.isEmpty()) return ""

        val hasChinese = s.any { it in '\u4E00'..'\u9FFF' }
        if (hasChinese) {
            // Normalize punctuation and remove OOV typographic symbols that disrupt Chinese tone sandhi
            s = s
                .replace(',', '，')
                .replace(';', '；')
                .replace('!', '！')
                .replace('?', '？')
                .replace(':', '：')
                .replace("——", "，")
                .replace("……", "，")
                .replace("...", "，")
                .replace("…", "，")
                .replace(Regex("[「」『』《》〈〉【】\\[\\]（）()“”\"'‘’·•]"), "")

            // Cleanly resolve embedded newlines so sherpa-onnx C++ tokenizer never splits mid-line or drops tones
            s = s
                .replace(Regex("([。！？；，：])\\s*\\n+\\s*"), "$1")
                .replace(Regex("\\s*\\n+\\s*"), "，")
                .replace(Regex("，{2,}"), "，")
                .trim()
            if (s.isEmpty()) return ""

            // Apply verified exact-tone Mandarin polyphone disambiguation
            for ((src, dst) in CONTEXT_POLYPHONES) {
                if (s.contains(src)) {
                    s = s.replace(src, dst)
                }
            }

            // Replace rare classical characters ONLY if they are absent from the loaded model's lexicon.txt
            val known = ensureLexiconCharsLoaded()
            if (known.isNotEmpty()) {
                val sb = StringBuilder(s.length)
                for (ch in s) {
                    if (ch in '\u4E00'..'\u9FFF' && ch !in known) {
                        sb.append(CLASSICAL_OOV_HOMOPHONES[ch] ?: ch)
                    } else {
                        sb.append(ch)
                    }
                }
                s = sb.toString()
            }

            val lastChar = s.last()
            val hasEndPunct = lastChar in charArrayOf('。', '！', '？', '；', '，', '.', '!', '?', ';')
            if (!hasEndPunct) {
                s = "$s。"
            }
        }
        if (s.contains("衰")) {
            s = s.replace("衰", "摔")
        }
        return s
    }

    private fun loadKnownLexiconChars(modelDir: File, m: SherpaModelManifest): Set<Char> {
        val chars = HashSet<Char>(8192)
        val lexFiles = m.lexiconFiles.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        for (lf in lexFiles) {
            val file = File(modelDir, lf)
            if (!file.exists()) continue
            try {
                file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        val word = line.substringBefore(' ').trim()
                        if (word.length == 1 && word[0] in '\u4E00'..'\u9FFF') {
                            chars.add(word[0])
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return chars
    }

    private var lastDialogueWasFemale = false

    fun resolveMultiRoleSid(segmentText: String, previousContext: String): Pair<Int, String> {
        val trimmed = segmentText.trim()
        val startsWithQuote = trimmed.startsWith("“") || trimmed.startsWith("\"") ||
            trimmed.startsWith("「") || trimmed.startsWith("『")
        val quoteStartIdx = listOf(trimmed.indexOf('“'), trimmed.indexOf('「'), trimmed.indexOf('『'))
            .filter { it >= 0 }.minOrNull() ?: -1
        val isDialogue = startsWithQuote || (quoteStartIdx in 0..4)

        if (!isDialogue) {
            return Pair(defaultNarratorSid, "旁白")
        }

        val prefixBeforeQuote = if (quoteStartIdx > 0) trimmed.substring(0, quoteStartIdx) else ""
        val attributionWindow = (previousContext.takeLast(32) + " " + prefixBeforeQuote).trim()

        val femaleCue = Regex("她|少女|女孩|女子|小姐|姑娘|夫人|母亲|妈妈|姐姐|妹妹|女声|娇声|轻声道|柔声|笑着问|娘亲|师姐|师妹|皇后|公主")
        val maleCue = Regex("他|少年|男孩|男子|先生|大叔|老者|父亲|爸爸|哥哥|弟弟|汉子|沉声道|喝道|冷哼|师兄|师弟|将军|陛下|大爷|小伙")

        val lastFemalePos = femaleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1
        val lastMalePos = maleCue.findAll(attributionWindow).lastOrNull()?.range?.last ?: -1

        val pickFemale = when {
            lastFemalePos > lastMalePos -> true
            lastMalePos > lastFemalePos -> false
            else -> !lastDialogueWasFemale
        }
        lastDialogueWasFemale = pickFemale

        return if (pickFemale) {
            Pair(defaultFemaleSid, "女角对话")
        } else {
            Pair(defaultMaleSid, "男角对话")
        }
    }

    fun release() {
        isReady = false
        synchronized(genLock) {
            audioCache.clear()
            releaseNativeLocked()
        }
    }

    private fun releaseNativeLocked() {
        val inst = nativeTts ?: return
        try {
            inst.javaClass.methods.firstOrNull { it.name == "release" && it.parameterTypes.isEmpty() }
                ?.invoke(inst)
        } catch (_: Exception) {}
        nativeTts = null
    }

    private fun createNativeOfflineTts(modelDir: File, m: SherpaModelManifest): Any {
        val pkg = "com.k2fsa.sherpa.onnx"
        val ttsCls = Class.forName("$pkg.OfflineTts")
        val cfgCls = Class.forName("$pkg.OfflineTtsConfig")
        val modelCfgCls = Class.forName("$pkg.OfflineTtsModelConfig")

        val ttsCfg = cfgCls.getDeclaredConstructor().newInstance()
        val modelCfg = modelCfgCls.getDeclaredConstructor().newInstance()

        val modelPath = File(modelDir, m.modelFile).absolutePath
        val tokensPath = if (m.tokensFile.isNotBlank()) File(modelDir, m.tokensFile).absolutePath else ""
        val dataDirPath = if (m.dataDir.isNotBlank()) File(modelDir, m.dataDir).absolutePath else ""
        val dictDirPath = if (m.dictDir.isNotBlank()) File(modelDir, m.dictDir).absolutePath else ""
        val lexiconPaths = m.lexiconFiles.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }
        val fstPaths = m.ruleFsts.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }
        val farPaths = m.ruleFars.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(",") { File(modelDir, it).absolutePath }

        when (m.modelType) {
            "matcha" -> {
                val matchaCls = Class.forName("$pkg.OfflineTtsMatchaModelConfig")
                val matchaCfg = matchaCls.getDeclaredConstructor().newInstance()
                val vocoderPath = File(modelDir, m.vocoderFile).absolutePath
                setProp(matchaCfg, "acousticModel", modelPath)
                setProp(matchaCfg, "vocoder", vocoderPath)
                setProp(matchaCfg, "tokens", tokensPath)
                if (lexiconPaths.isNotEmpty()) setProp(matchaCfg, "lexicon", lexiconPaths)
                if (dataDirPath.isNotEmpty()) setProp(matchaCfg, "dataDir", dataDirPath)
                if (dictDirPath.isNotEmpty()) setProp(matchaCfg, "dictDir", dictDirPath)
                setProp(matchaCfg, "noiseScale", 0.667f)
                setProp(matchaCfg, "lengthScale", 1.0f)
                setProp(modelCfg, "matcha", matchaCfg)
            }
            "kokoro" -> {
                val kokoroCls = Class.forName("$pkg.OfflineTtsKokoroModelConfig")
                val kokoroCfg = kokoroCls.getDeclaredConstructor().newInstance()
                val voicesPath = if (m.voicesFile.isNotBlank()) File(modelDir, m.voicesFile).absolutePath else ""
                setProp(kokoroCfg, "model", modelPath)
                setProp(kokoroCfg, "voices", voicesPath)
                setProp(kokoroCfg, "tokens", tokensPath)
                if (dataDirPath.isNotEmpty()) setProp(kokoroCfg, "dataDir", dataDirPath)
                if (dictDirPath.isNotEmpty()) setProp(kokoroCfg, "dictDir", dictDirPath)
                if (lexiconPaths.isNotEmpty()) setProp(kokoroCfg, "lexicon", lexiconPaths)
                setProp(kokoroCfg, "lengthScale", 1.0f)
                setProp(modelCfg, "kokoro", kokoroCfg)
            }
            else -> {
                val vitsCls = Class.forName("$pkg.OfflineTtsVitsModelConfig")
                val vitsCfg = vitsCls.getDeclaredConstructor().newInstance()
                setProp(vitsCfg, "model", modelPath)
                setProp(vitsCfg, "tokens", tokensPath)
                if (lexiconPaths.isNotEmpty()) setProp(vitsCfg, "lexicon", lexiconPaths)
                if (dataDirPath.isNotEmpty()) setProp(vitsCfg, "dataDir", dataDirPath)
                if (dictDirPath.isNotEmpty()) setProp(vitsCfg, "dictDir", dictDirPath)
                setProp(vitsCfg, "noiseScale", 0.52f)
                setProp(vitsCfg, "noiseScaleW", 0.65f)
                setProp(vitsCfg, "lengthScale", 1.0f)
                setProp(modelCfg, "vits", vitsCfg)
            }
        }

        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        setProp(modelCfg, "numThreads", threads)
        setProp(modelCfg, "debug", false)
        setProp(modelCfg, "provider", "cpu")

        setProp(ttsCfg, "model", modelCfg)
        if (fstPaths.isNotEmpty()) setProp(ttsCfg, "ruleFsts", fstPaths)
        if (farPaths.isNotEmpty()) setProp(ttsCfg, "ruleFars", farPaths)
        setProp(ttsCfg, "maxNumSentences", 1)

        val ctor = ttsCls.getConstructor(AssetManager::class.java, cfgCls)
        return ctor.newInstance(null, ttsCfg)
    }

    private fun setProp(target: Any, propName: String, value: Any) {
        val cap = propName.replaceFirstChar { it.uppercaseChar() }
        val setterName = "set$cap"
        val method = target.javaClass.methods.firstOrNull { m ->
            m.name == setterName && m.parameterTypes.size == 1 && isAssignable(m.parameterTypes[0], value.javaClass)
        }
        if (method != null) {
            method.invoke(target, value)
            return
        }
        try {
            val field = target.javaClass.getDeclaredField(propName)
            field.isAccessible = true
            field.set(target, value)
        } catch (_: NoSuchFieldException) {}
    }

    private fun isAssignable(paramType: Class<*>, valueType: Class<*>): Boolean {
        if (paramType.isAssignableFrom(valueType)) return true
        return when (paramType) {
            Int::class.javaPrimitiveType -> valueType == Int::class.javaObjectType
            Float::class.javaPrimitiveType -> valueType == Float::class.javaObjectType
            Boolean::class.javaPrimitiveType -> valueType == Boolean::class.javaObjectType
            else -> false
        }
    }

    private fun invokeIntMethod(target: Any, methodName: String, fallback: Int): Int {
        return try {
            val m = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterTypes.isEmpty() }
            (m?.invoke(target) as? Number)?.toInt() ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun extractFloatArray(obj: Any, getterName: String, fieldName: String): FloatArray {
        val m = obj.javaClass.methods.firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
        if (m != null) {
            return (m.invoke(obj) as? FloatArray) ?: FloatArray(0)
        }
        val f = obj.javaClass.getDeclaredField(fieldName)
        f.isAccessible = true
        return (f.get(obj) as? FloatArray) ?: FloatArray(0)
    }

    private fun extractInt(obj: Any, getterName: String, fieldName: String, fallback: Int): Int {
        val m = obj.javaClass.methods.firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
        if (m != null) {
            return (m.invoke(obj) as? Number)?.toInt() ?: fallback
        }
        return try {
            val f = obj.javaClass.getDeclaredField(fieldName)
            f.isAccessible = true
            (f.get(obj) as? Number)?.toInt() ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun parseManifest(obj: JSONObject): SherpaModelManifest {
        val spkList = mutableListOf<String>()
        val arr = obj.optJSONArray("speakers")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                spkList.add(arr.optString(i))
            }
        }
        val profiles = mutableListOf<SherpaSpeakerProfile>()
        val profArr = obj.optJSONArray("speakerProfiles")
        if (profArr != null) {
            for (i in 0 until profArr.length()) {
                val pObj = profArr.optJSONObject(i) ?: continue
                profiles.add(
                    SherpaSpeakerProfile(
                        sid = pObj.optInt("sid", 0),
                        gender = pObj.optString("gender", "N"),
                        f0 = pObj.optDouble("f0", 0.0).toFloat(),
                        style = pObj.optString("style", "")
                    )
                )
            }
        }
        return SherpaModelManifest(
            subdir = obj.optString("subdir", ""),
            modelType = obj.optString("modelType", "vits"),
            modelId = obj.optString("modelId", "bundled"),
            displayName = obj.optString("displayName", "内置神经网络语音 (纯离线)"),
            modelFile = obj.optString("modelFile", "model.onnx"),
            vocoderFile = obj.optString("vocoderFile", ""),
            voicesFile = obj.optString("voicesFile", ""),
            tokensFile = obj.optString("tokensFile", "tokens.txt"),
            lexiconFiles = obj.optString("lexiconFiles", ""),
            dataDir = obj.optString("dataDir", ""),
            dictDir = obj.optString("dictDir", ""),
            ruleFsts = obj.optString("ruleFsts", ""),
            ruleFars = obj.optString("ruleFars", ""),
            speakers = spkList,
            speakerProfiles = profiles
        )
    }

    private fun formatSpeakerLabel(sid: Int, gender: String, tag: String): String {
        val cleanTag = tag.trim()
        return if (cleanTag.isEmpty()) {
            "ID $sid · $gender"
        } else {
            "ID $sid · $gender · $cleanTag"
        }
    }

    private fun buildSpeakerOptions(m: SherpaModelManifest, count: Int): List<SherpaSpeakerOption> {
        val result = mutableListOf<SherpaSpeakerOption>()

        if (m.modelType == "matcha" && count == 1) {
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(0, "女声", "标准播音 · Matcha+Vocos 22kHz"),
                    sid = 0,
                    isFemale = true,
                    isMale = false
                )
            )
            return result
        }

        val shortTag = when {
            m.modelId.contains("fanchen", true) -> ""
            m.modelId.contains("melo", true) -> "MeloTTS-44kHz"
            m.modelType == "matcha" -> "Matcha+Vocos"
            m.modelType == "kokoro" -> "Kokoro"
            else -> m.modelId.uppercase().ifBlank { "VITS" }
        }

        if (count == 1) {
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(0, "女声", "情感电台 · 44.1kHz CD音质 · $shortTag"),
                    sid = 0,
                    isFemale = true,
                    isMale = false
                )
            )
            return result
        }

        // Use 100% acoustically verified speakerProfiles (real F0 gender & clarity ranking) when present!
        val validProfiles = m.speakerProfiles.filter { it.sid in 0 until count }
        if (validProfiles.isNotEmpty()) {
            val firstOpt = validProfiles.first()
            val firstGenderLabel = when (firstOpt.gender) {
                "M" -> "男声"
                "F" -> "女声"
                else -> "中性"
            }
            val firstTag = listOf(firstOpt.style.trim(), shortTag).filter { it.isNotEmpty() }.joinToString(" · ")
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(firstOpt.sid, firstGenderLabel, firstTag),
                    sid = firstOpt.sid,
                    isFemale = firstOpt.gender == "F",
                    isMale = firstOpt.gender == "M"
                )
            )

            val hasBothGenders = validProfiles.any { it.gender == "M" } && validProfiles.any { it.gender == "F" }
            if (hasBothGenders) {
                result.add(
                    SherpaSpeakerOption(
                        displayName = if (shortTag.isEmpty()) "多角色 · 实测真男女对话" else "多角色 · 实测真男女对话 · $shortTag",
                        sid = firstOpt.sid,
                        isFemale = false,
                        isMale = false,
                        isMultiRole = true
                    )
                )
            }

            for (p in validProfiles.drop(1)) {
                val gLabel = when (p.gender) {
                    "M" -> "男声"
                    "F" -> "女声"
                    else -> "中性"
                }
                val tag = listOf(p.style.trim(), shortTag).filter { it.isNotEmpty() }.joinToString(" · ")
                result.add(
                    SherpaSpeakerOption(
                        displayName = formatSpeakerLabel(p.sid, gLabel, tag),
                        sid = p.sid,
                        isFemale = p.gender == "F",
                        isMale = p.gender == "M"
                    )
                )
            }
            return result
        }

        // Honest fallback when F0 metadata wasn't generated: never fabricate fake sid%2 gender labels!
        result.add(SherpaSpeakerOption(if (shortTag.isEmpty()) "多角色 · 自动切换音色" else "多角色 · 自动切换音色 · $shortTag", 0, false, false, true))
        val showCount = minOf(count, 100)
        for (sid in 0 until showCount) {
            result.add(
                SherpaSpeakerOption(
                    displayName = formatSpeakerLabel(sid, "音色", shortTag),
                    sid = sid,
                    isFemale = false,
                    isMale = false
                )
            )
        }
        return result
    }

    private fun pickDefaultRoleSids(options: List<SherpaSpeakerOption>) {
        val females = options.filter { it.isFemale && !it.isMultiRole }
        val males = options.filter { it.isMale && !it.isMultiRole }
        val singles = options.filter { !it.isMultiRole }

        defaultMaleSid = males.firstOrNull()?.sid ?: singles.firstOrNull()?.sid ?: 0
        defaultFemaleSid = females.firstOrNull()?.sid
            ?: singles.firstOrNull { it.sid != defaultMaleSid }?.sid
            ?: defaultMaleSid
        defaultNarratorSid = males.getOrNull(1)?.sid
            ?: females.getOrNull(1)?.sid
            ?: defaultMaleSid
    }

    private fun copyAssetDir(am: AssetManager, assetPath: String, outDir: File) {
        val entries = am.list(assetPath) ?: return
        if (entries.isEmpty()) {
            am.open(assetPath).use { input ->
                FileOutputStream(outDir).use { output ->
                    input.copyTo(output, 65536)
                }
            }
            return
        }
        outDir.mkdirs()
        for (entry in entries) {
            val childAsset = "$assetPath/$entry"
            val subEntries = am.list(childAsset)
            val childOut = File(outDir, entry)
            if (subEntries != null && subEntries.isNotEmpty()) {
                copyAssetDir(am, childAsset, childOut)
            } else {
                try {
                    am.open(childAsset).use { input ->
                        FileOutputStream(childOut).use { output ->
                            input.copyTo(output, 65536)
                        }
                    }
                } catch (_: java.io.IOException) {
                    childOut.mkdirs()
                }
            }
        }
    }
}
