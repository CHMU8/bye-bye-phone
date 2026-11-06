// Deterministic development content. It deliberately remains pending review.
import { mkdirSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const root=fileURLToPath(new URL('../../',import.meta.url));
const poems=[
 ['静夜思','李白','床前明月光，疑是地上霜','举头望明月，低头思故乡'],
 ['春晓','孟浩然','春眠不觉晓，处处闻啼鸟','夜来风雨声，花落知多少'],
 ['登鹳雀楼','王之涣','白日依山尽，黄河入海流','欲穷千里目，更上一层楼'],
 ['悯农·其二','李绅','锄禾日当午，汗滴禾下土','谁知盘中餐，粒粒皆辛苦'],
 ['江雪','柳宗元','千山鸟飞绝，万径人踪灭','孤舟蓑笠翁，独钓寒江雪'],
 ['相思','王维','红豆生南国，春来发几枝','愿君多采撷，此物最相思'],
 ['鹿柴','王维','空山不见人，但闻人语响','返景入深林，复照青苔上'],
 ['竹里馆','王维','独坐幽篁里，弹琴复长啸','深林人不知，明月来相照'],
 ['鸟鸣涧','王维','人闲桂花落，夜静春山空','月出惊山鸟，时鸣春涧中'],
 ['寻隐者不遇','贾岛','松下问童子，言师采药去','只在此山中，云深不知处'],
 ['所见','袁枚','牧童骑黄牛，歌声振林樾','意欲捕鸣蝉，忽然闭口立'],
 ['小池','杨万里','泉眼无声惜细流，树阴照水爱晴柔','小荷才露尖尖角，早有蜻蜓立上头'],
 ['池上','白居易','小娃撑小艇，偷采白莲回','不解藏踪迹，浮萍一道开'],
 ['绝句','杜甫','两个黄鹂鸣翠柳，一行白鹭上青天','窗含西岭千秋雪，门泊东吴万里船'],
 ['咏柳','贺知章','碧玉妆成一树高，万条垂下绿丝绦','不知细叶谁裁出，二月春风似剪刀'],
 ['凉州词','王翰','葡萄美酒夜光杯，欲饮琵琶马上催','醉卧沙场君莫笑，古来征战几人回'],
 ['凉州词','王之涣','黄河远上白云间，一片孤城万仞山','羌笛何须怨杨柳，春风不度玉门关'],
 ['出塞','王昌龄','秦时明月汉时关，万里长征人未还','但使龙城飞将在，不教胡马度阴山'],
 ['芙蓉楼送辛渐','王昌龄','寒雨连江夜入吴，平明送客楚山孤','洛阳亲友如相问，一片冰心在玉壶'],
 ['送元二使安西','王维','渭城朝雨浥轻尘，客舍青青柳色新','劝君更尽一杯酒，西出阳关无故人'],
 ['黄鹤楼送孟浩然之广陵','李白','故人西辞黄鹤楼，烟花三月下扬州','孤帆远影碧空尽，唯见长江天际流'],
 ['望庐山瀑布','李白','日照香炉生紫烟，遥看瀑布挂前川','飞流直下三千尺，疑是银河落九天'],
 ['早发白帝城','李白','朝辞白帝彩云间，千里江陵一日还','两岸猿声啼不住，轻舟已过万重山'],
 ['赠汪伦','李白','李白乘舟将欲行，忽闻岸上踏歌声','桃花潭水深千尺，不及汪伦送我情'],
];
const words=[['apple','苹果'],['banana','香蕉'],['cat','猫'],['dog','狗'],['bird','鸟'],['fish','鱼'],['red','红色'],['blue','蓝色'],['book','书'],['pen','钢笔'],['sun','太阳'],['moon','月亮'],['tree','树'],['flower','花'],['water','水'],['milk','牛奶']];
const questions=[];
for(const [index,stage] of ['primary','junior','senior'].entries()){
 const common=(subject,id)=>({id:`dev-${stage}-${subject}-${id}`,version:1,subject,stage,gradeTags:[],knowledgePointIds:[`dev-${subject}`],difficulty:index+1,reviewStatus:'pending',normalizationVersion:'1.0.0'});
 let n=0;
 for(let a=0;a<words.length&&n<96;a++)for(let b=a+1;b<words.length&&n<96;b++){
  const candidates=[a,b,...words.map((_,i)=>i).filter(i=>i!==a&&i!==b).slice(0,5)];
  questions.push({...common('english',++n),prompt:`选出分别表示“${words[a][1]}”和“${words[b][1]}”的两个英文单词。`,answerType:'english_select2',options:candidates.map(i=>({id:words[i][0],text:words[i][0]})),correctOptionIds:[words[a][0],words[b][0]],explanation:`${words[a][0]} 表示${words[a][1]}，${words[b][0]} 表示${words[b][1]}。两个都选对才完成本题。`,sourceNote:'研发原创词汇配对，年级适配与答案待人工审校。'});
 }
 n=0;
 for(const [title,author,...couplets] of poems)for(const couplet of couplets){
  const [a,b]=couplet.split('，');
  for(const upper of [true,false])questions.push({...common('chinese',++n),prompt:`补全${author}《${title}》中的诗句。\n${upper?'________':a}，${upper?b:'________'}。`,answerType:'poem_text',acceptedAnswers:[upper?a:b],explanation:`完整诗句为“${a}，${b}”。先读懂语意，再回到原题补全。`,sourceNote:`据${author}《${title}》研发录入，文字版本与学段适配待人工审校。`});
 }
 for(let i=1;i<=96;i++){
  const a=i+2,b=i%9+2;
  const prompt=index===0?`${a} + ${b} = ________`:index===1?`若 ${b}x + ${a} = ${a+b*i}，则 x = ________`:`已知数列 aₙ = ${b}n + ${a}，求 a${i} 的值。`;
  const answer=index===0?a+b:index===1?i:b*i+a;
  questions.push({...common('math',i),prompt,answerType:'math_ascii',mathAnswerMode:'integer',caseSensitive:true,acceptedAnswers:[String(answer)],explanation:index===0?`${a} 加 ${b} 得 ${answer}。` :index===1?`两边减去 ${a}，再除以 ${b}，得到 x = ${answer}。`:`将 n = ${i} 代入，${b} × ${i} + ${a} = ${answer}。`,sourceNote:'研发原创参数题，学段适配与解析待人工审校。'});
 }
}
mkdirSync(`${root}/content/development`,{recursive:true});
writeFileSync(`${root}/content/development/bundle.json`,JSON.stringify({schemaVersion:1,id:'development-20261106-v1',version:'0.1.0-dev',ruleVersion:'1.0.0',channel:'development',reviewNotice:'仅供开发验证，未经过人工审校，不得发布给儿童使用。',questions},null,2)+'\n');
console.log(`Generated ${questions.length} pending-review development questions.`);
