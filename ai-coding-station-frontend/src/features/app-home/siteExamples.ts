export type SiteExample = {
  title: string
  prompt: string
}

/** 前四个放在按钮上，其余在输入框里轮换。空输入回车时创建当前轮到的那条。 */
export const featuredExamples: SiteExample[] = [
  {
    title: '山间咖啡馆',
    prompt: '做一家咖啡馆的官网，店名叫山岚，首屏放一张横版门店照片，再放菜单、营业时间和门店环境，菜单可以按咖啡、茶、甜点切换。',
  },
  {
    title: '摄影师作品集',
    prompt: '设计一个摄影师作品集网站，摄影师叫林野，有作品分类筛选、个人介绍和联系表单，表单要校验邮箱格式。',
  },
  {
    title: '健身房官网',
    prompt: '做一个健身房官网，店名叫野火训练，包含课程表、月卡和年卡价格切换、教练介绍和可以展开的常见问题。',
  },
  {
    title: '航天任务科普',
    prompt: '做一个介绍神舟二十号载人飞行任务的科普网站，发射时间、乘组成员和任务内容要用可核对的公开资料，并写明来源。',
  },
]

export const rotatingExamples: SiteExample[] = [
  {
    title: '社区花店',
    prompt: '做一个花店官网，店名叫半夏，有花束展示、节日推荐和预约表单，整体清新自然。',
  },
  {
    title: '山居民宿',
    prompt: '做一个山居民宿官网，店名叫松间，介绍房间、周边散步路线、入住须知和预订方式，风格安静温暖。',
  },
  {
    title: '独立书店',
    prompt: '做一个独立书店官网，店名叫晚灯，展示本月选书、店内活动和营业时间，可以按文学、艺术、生活切换书单。',
  },
  {
    title: '陶艺工作室',
    prompt: '做一个陶艺工作室官网，店名叫泥声，介绍体验课、作品展示、课程价格和预约方式。',
  },
  {
    title: '宠物诊所',
    prompt: '做一个社区宠物诊所官网，店名叫安安，包含门诊时间、常见服务、医生介绍和预约表单，表单要校验手机号。',
  },
  {
    title: '城市骑行',
    prompt: '做一个城市骑行俱乐部官网，介绍周末路线、活动报名、装备建议和联系方式，页面要适合手机浏览。',
  },
]

export function rotatingAt(index: number): SiteExample {
  return rotatingExamples[index % rotatingExamples.length] ?? rotatingExamples[0]!
}

export function placeholderFor(example: SiteExample) {
  return `使用 AI Coding 高效创建一个可部署的网站、幻灯片，比如：${example.title} ……`
}

/** 有输入就用输入；空输入回车时用当前轮换到的示例。 */
export function promptToCreate(input: string, current: SiteExample) {
  const text = input.trim()
  return text || current.prompt
}
