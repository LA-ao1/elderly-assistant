import crypto from 'node:crypto';
import { DbAdapter } from './adapter';

export interface FraudKeywordRule {
  id: string;
  pattern: string;
  score: number;
  category: string;
}

export interface FraudRulesPayload {
  version: number;
  updated_at: string;
  blocked_phone_prefixes: string[];
  blocked_phones: string[];
  keyword_rules: FraudKeywordRule[];
  url_patterns: string[];
}

export function computeSha256(content: string): string {
  return crypto.createHash('sha256').update(content, 'utf8').digest('hex');
}

export const INITIAL_FRAUD_RULES_V1: FraudRulesPayload = {
  version: 1,
  updated_at: '2026-12-01T00:00:00.000Z',
  blocked_phone_prefixes: ['00', '+00', '9521', '170', '171'],
  blocked_phones: ['17000000000', '0085299998888'],
  keyword_rules: [
    {
      id: 'kw_police',
      pattern: '公检法|通缉令|安全账户|涉嫌洗钱|资金清查|逮捕令',
      score: 65,
      category: '冒充公检法',
    },
    {
      id: 'kw_screen_share',
      pattern: '屏幕共享|下载会议软件|远程协助转账|开启共享屏幕|云视讯|银联会议',
      score: 60,
      category: '诱导屏幕共享',
    },
    {
      id: 'kw_prize_fee',
      pattern: '中奖|领红包|先交手续费|保证金|解冻费|刷单返利',
      score: 50,
      category: '中奖/刷单诈骗',
    },
    {
      id: 'kw_kefu_cancel',
      pattern: '百万保障|自动扣费|关闭免密|取消续费|客服退款',
      score: 55,
      category: '冒充客服关闭扣费',
    },
    {
      id: 'kw_invest',
      pattern: '高额回报|稳赚不赔|内部消息|养老投资|原始股|大师带单',
      score: 50,
      category: '虚假养老投资',
    },
    {
      id: 'kw_relative_emergency',
      pattern: '出车祸|急需用钱|手术费|换了新手机号|别告诉家里人',
      score: 45,
      category: '冒充亲友借钱',
    },
    {
      id: 'kw_otp_steal',
      pattern: '把验证码发我|告诉我验证码|提供银行卡密码|转账到指定账户',
      score: 60,
      category: '窃取验证码与转账',
    },
  ],
  url_patterns: [
    'https?://[^\\s]*\\.(xyz|top|cc|vip|buzz|icu)(/|$)',
    'https?://\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?/',
  ],
};

interface SeedNewsItem {
  id: string;
  title: string;
  category: '民生' | '防骗' | '养生';
  summary: string;
  content: string;
  daysAgo: number;
}

const SEED_NEWS_ITEMS: SeedNewsItem[] = [
  // 民生 (7)
  {
    id: 'news_ms_01',
    title: '各地社区养老助餐点持续扩容，老年人凭敬老卡享优惠',
    category: '民生',
    summary: '今年多地新建一批社区长者食堂，提供低油低盐适老餐食，并支持送餐上门服务。',
    content:
      '记者从民政部门了解到，全国各地正在加快推进社区长者食堂建设。新建助餐点普遍推出一荤两素、两荤一素等平价套餐，注重软烂易消化和低盐低油搭配。\n\n年满六十周岁的居民凭身份证或敬老卡即可享受阶梯补贴，行动不便的高龄独居老人还可预约社区志愿者免费送餐上门，切实解决做饭难问题。',
    daysAgo: 1,
  },
  {
    id: 'news_ms_02',
    title: '医保电子凭证刷脸结算覆盖更多基层医院，看病忘带卡也能报销',
    category: '民生',
    summary: '多家社区卫生服务中心和二甲以上医院已配备医保刷脸终端，挂号取药更方便。',
    content:
      '针对老年人出门看病常忘带实体医保卡的情况，各地医保部门正在基层医院和定点药店推广医保刷脸结算终端。\n\n长辈在窗口只需面向屏幕完成刷脸核验，即可直接办理挂号、缴费和医保统筹报销，不需要繁琐的手机操作，也无需担心忘带卡片来回奔波。',
    daysAgo: 2,
  },
  {
    id: 'news_ms_03',
    title: '多地推出适老化居家改造补贴，安装扶手和防滑垫可在线申请',
    category: '民生',
    summary: '卫生间防滑地面、墙面安全扶手、感应小夜灯等适老改造项目纳入补贴清单。',
    content:
      '为减少老年人在家跌倒风险，多个城市继续实施家庭适老化改造补贴政策。改造内容涵盖卫生间防滑处理、马桶旁助力扶手、淋浴折叠椅、床边护栏及夜间感应灯等实用设施。\n\n有需要的家庭可由子女通过政务服务平台代为提交申请，或直接前往所在社区居委会登记办理。',
    daysAgo: 3,
  },
  {
    id: 'news_ms_04',
    title: '全国铁路持续优化老年旅客服务，优先安排下铺并支持电话订票',
    category: '民生',
    summary: '年满六十岁旅客购票系统自动优先分配下铺，车站设有爱心通道与人工服务窗口。',
    content:
      '铁路部门介绍，目前购票系统在余票充足时会自动为六十周岁及以上老年旅客优先配售下铺席位；同笔订单包含多人时，系统也会尽量安排相邻铺位或座位。\n\n此外，各大火车站保留现金购票窗口与人工引导台，重点旅客可通过亲友提前预约轮椅接送和优先进站服务。',
    daysAgo: 4,
  },
  {
    id: 'news_ms_05',
    title: '冬季供暖与水电气便民服务热线汇总，遇到故障请认准官方号码',
    category: '民生',
    summary: '提醒居民保存社区物业及水电气官方抢修电话，切勿轻信楼道小广告高价维修。',
    content:
      '进入采暖与用电高峰季，居民家中如遇暖气不热、水管渗漏或燃气灶具异常，应第一时间拨打物业服务中心或供水、供电、燃气公司官方客服热线报修。\n\n切勿随意拨打贴在防盗门或楼道墙面的非正规维修小广告电话，以免遭遇漫天要价或配件以次充好。',
    daysAgo: 5,
  },
  {
    id: 'news_ms_06',
    title: '养老金资格认证更省心：全年随时可办，支持静默认证与上门协助',
    category: '民生',
    summary: '社保部门通过大数据比对实现多数老人无感认证，不会操作手机也可请社区协助。',
    content:
      '人社部门提醒，退休人员养老金领取资格认证已取消集中固定月份限制，改为全年滚动认证，每次认证间隔不超过十二个月即可。\n\n多数老人通过医保就医、铁路出行等实名数据即可完成静默认证；确实需要人工核验的高龄或行动不便老人，可联系社区网格员预约上门服务。',
    daysAgo: 6,
  },
  {
    id: 'news_ms_07',
    title: '公园与文化馆推出长者公益课堂，免费教授手机摄影与书画欣赏',
    category: '民生',
    summary: '多家市级文化馆开设银龄兴趣班，采用大屏慢讲模式丰富老年人精神文化生活。',
    content:
      '为丰富社区长辈的日常文化生活，多地文化馆与街道党群服务中心陆续开设公益银龄课堂，课程涵盖手机拍全家福、广场健身操、书法入门和戏曲赏析。\n\n授课老师采取慢语速、手把手示范的方式，欢迎有兴趣的长辈结伴报名参与。',
    daysAgo: 7,
  },

  // 防骗 (7)
  {
    id: 'news_fp_01',
    title: '警惕“微信百万保障即将扣费”骗局！官方功能永久免费不会自动扣款',
    category: '防骗',
    summary: '凡是自称客服要求下载会议软件、开启屏幕共享来关闭扣费的，百分之百是诈骗。',
    content:
      '近期针对中老年群体的“冒充客服关闭百万保障”诈骗高发。骗子会来电谎称您的微信或支付宝开通了“百万保障”服务，免费期即将结束，每月将自动扣除数百至上千元。\n\n请务必牢记：微信“百万保障”是官方自带的免费安全服务，永远不会自动扣费！任何让您下载陌生会议软件、开启“屏幕共享”或提供银行卡验证码的操作，都是诈骗，请立即挂断电话并告知儿女。',
    daysAgo: 1,
  },
  {
    id: 'news_fp_02',
    title: '公检法机关绝不会通过电话要求转账到“安全账户”',
    category: '防骗',
    summary: '接到自称公安、检察院或法院称您涉嫌洗钱的陌生来电，请第一时间挂断并核实。',
    content:
      '反诈中心提醒，冒充公检法诈骗常以“您的身份证被盗用涉嫌洗钱”“已签发通缉令”等严厉话术制造恐慌，并要求您保密、不告诉家人，把存款转入所谓的“安全账户”接受资金清查。\n\n警方郑重提示：公检法机关绝不存在“安全账户”，绝不会通过微信发送通缉令，更不会要求群众转账自证清白。遇到此类电话请直接挂断，联系儿女或拨打 110 核实。',
    daysAgo: 2,
  },
  {
    id: 'news_fp_03',
    title: '陌生快递里的“刮奖卡片”别乱扫！扫码领鸡蛋可能落入刷单圈套',
    category: '防骗',
    summary: '收到莫名寄来的廉价礼品和扫码领现金卡片，切勿扫描二维码或进群做任务。',
    content:
      '不少长辈近期收到没有网购过的陌生快递，拆开后是一包纸巾或小挂件，附带一张印着“扫码领五十元红包和一提鸡蛋”的精制卡片。\n\n警方揭秘，这类卡片实为刷单诈骗引流工具。扫码进群后骗子先发几元小红包博取信任，随后诱导下载陌生软件垫资做任务，导致大额资金被骗。收到不明快递卡片请直接丢弃，不要扫码。',
    daysAgo: 3,
  },
  {
    id: 'news_fp_04',
    title: '“屏幕共享”等于把手机和银行卡密码直接交给骗子看',
    category: '防骗',
    summary: '开启屏幕共享后，您收到的每一条银行短信验证码对方都能实时看到。',
    content:
      '很多长辈不了解什么是“屏幕共享”。简单来说，一旦在骗子指导下打开视频会议软件的屏幕共享功能，您手机屏幕上显示的所有画面，包括输入的密码、银行卡号以及刚收到的短信验证码，都会同步直播到骗子电脑上。\n\n请牢记：绝不与任何陌生人开启屏幕共享，也绝不按照陌生电话指示安装不明软件。',
    daysAgo: 4,
  },
  {
    id: 'news_fp_05',
    title: '警惕“高息养老理财”与“免费旅游推销”，守护好自己的养老钱',
    category: '防骗',
    summary: '承诺年化收益超过百分之十、稳赚不赔的养老项目和保健品投资均属高危陷阱。',
    content:
      '不法分子常通过免费体检、发鸡蛋、组织低价一日游等方式拉近与长辈的感情，随后推销所谓“养老基地分红”“国家补贴原始股”或天价保健品，宣称保本高息、稳赚不赔。\n\n金融监管部门提醒，天上不会掉馅饼，高收益必然伴随高风险。凡涉及大额投资或购买昂贵保健品，一定要先和儿女商量，切勿独自转账。',
    daysAgo: 5,
  },
  {
    id: 'news_fp_06',
    title: '亲友发消息说“换号码急借钱”？务必先打原手机号或视频确认',
    category: '防骗',
    summary: 'AI 换脸和盗号诈骗日益隐蔽，凡涉及转账借钱务必通过熟悉渠道电话核实。',
    content:
      '如果微信上突然有“孩子”或“老同学”发消息说手机掉水里换了新号，或者遇到急事需要立刻转一笔钱，千万不要因为着急就直接打款。\n\n正确的做法是：立刻拨打您通讯录里原本保存的亲友电话，或者发起长时间视频通话并询问只有家人才知道的生活细节，确认无误后再做决定。',
    daysAgo: 6,
  },
  {
    id: 'news_fp_07',
    title: '收到带不明链接的“医保停用”“快递滞留”短信千万别点',
    category: '防骗',
    summary: '仿冒官方短信常诱导点击钓鱼网址填写银行卡与密码，应通过官方渠道查询。',
    content:
      '近期出现多起仿冒医保局、水电公司或快递驿站的诈骗短信，称“您的医保卡即将停用，请点击链接更新资料”，网址往往以奇怪的英文后缀结尾。\n\n点开后会跳转到高度逼真的假网页，要求输入身份证号、银行卡号和短信验证码。请记住：官方业务绝不通过陌生短信短链索要银行卡密码，看到可疑短信直接删除即可。',
    daysAgo: 7,
  },

  // 养生 (7)
  {
    id: 'news_ys_01',
    title: '秋冬季节早起记住“三个半分钟”，预防体位性低血压和头晕',
    category: '养生',
    summary: '醒后先躺半分钟、坐起靠床半分钟、双腿下垂坐床沿半分钟，再慢慢起身站立。',
    content:
      '心血管医生提醒，清晨气温较低、血管收缩，老年人起床动作过猛容易引起脑部短暂供血不足，导致眼前发黑甚至跌倒。\n\n建议每天坚持“三个半分钟”：早上醒来先在床上静躺半分钟，活动活动手脚；接着缓慢坐起来倚靠床头半分钟；最后把双腿垂到床边再坐半分钟，感觉头不晕后再站起来穿衣行走。',
    daysAgo: 1,
  },
  {
    id: 'news_ys_02',
    title: '老年人喝水有讲究：少量多次温开水，别等口渴了才猛灌',
    category: '养生',
    summary: '长辈口渴感较迟钝，建议每天分次饮用温白开，晨起和睡前两小时适量补水。',
    content:
      '随着年龄增长，人体的口渴中枢敏感度会下降，很多长辈不觉得渴就一整天不喝水，容易造成血液黏稠和便秘。\n\n营养师建议，健康老年人每天可饮用一千五百毫升左右温开水，每次喝一百到一百五十毫升，小口慢饮。早上起床后喝半杯温水有助于促进循环；夜间为避免频繁起夜影响睡眠，睡前一小时尽量少喝水。',
    daysAgo: 2,
  },
  {
    id: 'news_ys_03',
    title: '每天散步三十分钟怎么走更护膝？选对鞋子和路面很关键',
    category: '养生',
    summary: '优先选择塑胶步道或平整公园路面，避开反复爬陡坡，走路微微出汗即可。',
    content:
      '健步走是最适合中老年人的日常锻炼方式，但方法不当也会加重膝关节磨损。医生建议，外出散步应穿鞋底有缓冲弹性、防滑合脚的运动鞋，尽量选择平坦的塑胶步道或公园地面，减少长时间上下楼梯和爬陡坡。\n\n步速以能够顺畅说话、身体微微发热出汗为宜，运动前先轻轻活动踝关节和膝关节两分钟。',
    daysAgo: 3,
  },
  {
    id: 'news_ys_04',
    title: '控盐小妙招：出锅前再放盐，善用葱姜蒜和醋提鲜更健康',
    category: '养生',
    summary: '每日食盐建议不超过五克，减少咸菜酱料摄入有助于平稳血压。',
    content:
      '高盐饮食是诱发高血压的重要因素。很多长辈觉得菜淡了没味道，其实只要调整放盐顺序就能既减盐又好吃：炒菜时快出锅再放盐，盐分附着在菜表面，舌头更容易尝出咸味，用盐量可减少三成。\n\n平时还可用葱、姜、蒜、花椒、香菇或少量食醋增加香味，尽量少吃腌制咸菜和重盐加工肉类。',
    daysAgo: 4,
  },
  {
    id: 'news_ys_05',
    title: '降压药与降糖药不可擅自停药，按时服药并定期记录数值',
    category: '养生',
    summary: '血压血糖刚稳定时切忌自行减量或停药，调整方案应先咨询社区或医院医生。',
    content:
      '不少慢性病长辈看到这几天血压测着正常，就以为病好了把药停掉，结果几天后血压大幅反弹，反而增加心脑血管意外风险。\n\n药师提示，慢性病用药讲究长期平稳控制。建议在家里准备固定药盒，搭配手机定时提醒按时服药，每周记录两三次早晚血压或空腹血糖，复诊时带给医生作为调药依据。',
    daysAgo: 5,
  },
  {
    id: 'news_ys_06',
    title: '午休二十分钟最提神：别趴桌睡，饭后稍走动再小憩',
    category: '养生',
    summary: '合理午睡有助于下午精神饱满，时间控制在二十分钟至半小时为宜。',
    content:
      '适量午睡能让大脑和心脏得到短暂放松，但午睡时间过长反而容易进入深睡眠，醒来后头昏脑胀，还可能影响晚上入睡。\n\n建议午饭后先慢慢溜达或静坐二十分钟帮助消化，再躺下或靠在舒适躺椅上闭目养神二十到三十分钟，注意盖好薄毯保护腹部和膝盖不受凉。',
    daysAgo: 6,
  },
  {
    id: 'news_ys_07',
    title: '餐桌上的优质蛋白不可少：鱼肉蛋奶豆腐均衡吃，预防肌肉流失',
    category: '养生',
    summary: '老年人不能一味清淡只喝粥吃咸菜，适量补充优质蛋白才能走路更有劲。',
    content:
      '很多长辈认为年纪大了要吃得越素越好，长期只吃白粥配小菜，容易引起营养不良和腿脚无力。\n\n营养专家指出，老年人更需要充足的优质蛋白质来维持肌肉力量和免疫力。建议每天保证一个鸡蛋、一杯牛奶或无糖酸奶，三餐中适当搭配清蒸鱼、瘦肉丝、豆腐等软嫩好消化的蛋白食物，再配以深色蔬菜，营养更全面。',
    daysAgo: 7,
  },
];

export function seedDatabase(db: DbAdapter): void {
  const now = Date.now();

  db.transaction(() => {
    const existingRule = db.prepare('SELECT COUNT(1) AS cnt FROM fraud_rules').get<{ cnt: number }>();
    if (!existingRule || existingRule.cnt === 0) {
      const rulesJson = JSON.stringify(INITIAL_FRAUD_RULES_V1);
      const sha256 = computeSha256(rulesJson);
      db.prepare(
        'INSERT INTO fraud_rules (version, rules_json, sha256, created_at) VALUES (?, ?, ?, ?)',
      ).run(1, rulesJson, sha256, now);
    }

    const existingNews = db.prepare('SELECT COUNT(1) AS cnt FROM news_items').get<{ cnt: number }>();
    if (!existingNews || existingNews.cnt === 0) {
      const insertNews = db.prepare(
        'INSERT INTO news_items (id, title, category, summary, content, published_at) VALUES (?, ?, ?, ?, ?, ?)',
      );
      for (const item of SEED_NEWS_ITEMS) {
        const publishedAt = now - item.daysAgo * 24 * 60 * 60 * 1000;
        insertNews.run(item.id, item.title, item.category, item.summary, item.content, publishedAt);
      }
    }
  });
}
