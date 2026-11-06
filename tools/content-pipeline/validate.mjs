import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { resolve } from 'node:path'
const punctuation='，。！？；：、,.!?;:…—“”‘’「」『』（）()《》〈〉【】[]·'
const normalizePoem=s=>s.normalize('NFC').replace(/\s/gu,'').split('').filter(c=>!punctuation.includes(c)).join('')
const normalizeMath=s=>s.trim().replace(/[０-９Ａ-Ｚａ-ｚ]/g,c=>String.fromCharCode(c.charCodeAt(0)-0xfee0))
export function validateBundle(bundle,{release=false}={}) {
 const errors=[];const check=(test,message)=>{if(!test)errors.push(message)}
 check(bundle.schemaVersion===1&&bundle.ruleVersion==='1.0.0','unsupported schema or rules')
 check(Array.isArray(bundle.questions),'questions must be an array');if(!Array.isArray(bundle.questions))return errors
 check(!release||bundle.channel==='release','development content cannot be released')
 const seen=new Set()
 for(const q of bundle.questions){
  const id=String(q.id);check(!seen.has(id),`duplicate ID ${id}`);seen.add(id)
  check(['primary','junior','senior'].includes(q.stage)&&['english','chinese','math'].includes(q.subject),`${id} invalid stage/subject`)
  check([1,2,3].includes(q.difficulty)&&q.normalizationVersion==='1.0.0',`${id} invalid normalization/difficulty`)
  check(typeof q.prompt==='string'&&q.prompt.trim().length>0&&q.prompt.length<=2000&&typeof q.explanation==='string'&&q.explanation.trim().length>0,`${id} missing prompt/explanation`)
  check(Array.isArray(q.gradeTags)&&Array.isArray(q.knowledgePointIds)&&q.knowledgePointIds.length>0,`${id} missing scope`)
  check(!release||q.reviewStatus==='approved'&&typeof q.reviewedBy==='string'&&q.reviewedBy.length>0&&typeof q.reviewedAt==='string',`${id} lacks human review record`)
  if(q.subject==='english'){
   check(q.answerType==='english_select2'&&q.options?.length===7&&new Set(q.options?.map(o=>o.id)).size===7&&new Set(q.options?.map(o=>o.text)).size===7,`${id} requires seven distinct options`)
   check(q.correctOptionIds?.length===2&&new Set(q.correctOptionIds).size===2&&q.correctOptionIds.every(i=>q.options?.some(o=>o.id===i)),`${id} requires two correct options`)
  }else{
   check(Array.isArray(q.acceptedAnswers)&&q.acceptedAnswers.length>0,`${id} missing accepted answers`)
   for(const value of q.acceptedAnswers??[]){
    if(typeof value!=='string'){errors.push(`${id} answer must be text`);continue}
    if(q.subject==='chinese')check(q.answerType==='poem_text'&&[...value].length<=64&&normalizePoem(value).length>0,`${id} invalid poem answer`)
    else check(q.answerType==='math_ascii'&&['integer','token'].includes(q.mathAnswerMode)&&normalizeMath(value).length<=32&&(q.mathAnswerMode==='integer'?/^[0-9]+$/:/^[A-Za-z0-9]+$/).test(normalizeMath(value)),`${id} invalid math answer`)
   }
  }
 }
 for(const stage of ['primary','junior','senior'])for(const subject of ['english','chinese','math']){
  const group=bundle.questions.filter(q=>q.stage===stage&&q.subject===subject)
  check(group.length>=96,`${stage}/${subject} cannot support worst-case penalty path`)
  for(const q of group){const reachable=group.filter(other=>other.difficulty===q.difficulty || Math.abs(other.difficulty-q.difficulty)===1&&other.knowledgePointIds?.some(p=>q.knowledgePointIds?.includes(p)))
   check(reachable.length>=96,`${q.id} has insufficient fallback capacity`)}
 }
 return errors
}
if(process.argv[1]&&resolve(process.argv[1])===fileURLToPath(import.meta.url)){
 const release=process.argv.includes('--release');const path=process.argv.find(v=>v.endsWith('.json'))??fileURLToPath(new URL('../../content/development/bundle.json',import.meta.url))
 const bundle=JSON.parse(readFileSync(path,'utf8'));const errors=validateBundle(bundle,{release})
 if(errors.length){console.error(errors.slice(0,20).join('\n'));console.error(`${errors.length} validation errors`);process.exitCode=1}
 else console.log(`Validated ${bundle.questions.length} ${bundle.channel} questions. Human review is ${release?'required':'still pending'}.`)
}
