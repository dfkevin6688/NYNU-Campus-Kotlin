package cn.nynu.campusdemo

import org.json.JSONObject

/** Builds the existing in-page reader expressions only. Does not authenticate or navigate a page. */
internal object AcademicReadScripts {
    private fun sameLocation(document: SchoolDocument): String =
        "location.href.split('#')[0]===new URL(${JSONObject.quote(document.url)}).href"

    fun forDocument(document: SchoolDocument, reader: String): String =
        "(()=>{const generation=${document.generation};" +
            "if(!(${sameLocation(document)})||window.__nynuAcademicResult?.generation>=generation)return;" +
            "const state={generation,identity:null,result:null};window.__nynuAcademicResult=state;" +
            "const current=()=>window.__nynuAcademicResult===state&&(${sameLocation(document)});" +
            "const read=()=>{if(current())($reader)(state,current);};" +
            "if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',read,{once:true});" +
            "else read();})()"

    fun observe(document: SchoolDocument, includeIdentity: Boolean): String {
        val identity = if (includeIdentity) "state.identity" else "null"
        return "(()=>{const state=window.__nynuAcademicResult;" +
            "if(!(${sameLocation(document)})||state?.generation!==${document.generation})return null;" +
            "const identity=$identity,result=state.result;" +
            "return identity||result?{identity,result}:null;})()"
    }

    fun resumeTimetable(document: SchoolDocument, timetable: JSONObject): String =
        "(()=>{const state=window.__nynuAcademicResult;" +
            "if(!(${sameLocation(document)})||state?.generation!==${document.generation}||" +
            "!Array.isArray(state.result?.cells)||typeof state.resumeTimetable!=='function')return false;" +
            "const resume=state.resumeTimetable;state.resumeTimetable=null;state.result=null;" +
            "resume($timetable);return true;})()"

    @JvmStatic
    fun build(academicReader: String, scheduleReader: () -> String, requestedAccount: String,
              kind: String, nativeSchedule: Boolean, sessionOnly: Boolean, grades: Boolean,
              curriculum: Boolean, classroomQuery: JSONObject?, debugLogging: Boolean): String {
        if (kind == "account" && !nativeSchedule) {
            return "((state,current)=>{if(current())state.result={code:'unsupported'," +
                "error:'旧课表同步入口已停用，请从课表页同步。'};})"
        }
        val args = JSONObject.quote(requestedAccount)
        val academic = "__nynuAcademicReader"
        val shared = ",__nynuAcademicReadContext"
        val identityKind = when {
            nativeSchedule -> "identity-verified"
            kind == "account" || sessionOnly -> "identity"
            else -> "identity-basic"
        }
        val nativeRoomCells = nativeSchedule && classroomQuery != null &&
            classroomQuery.optString("op") == "search" && classroomQuery.optString("mode") == "time"
        val load = when {
            sessionOnly -> "{...identity,session:true}"
            classroomQuery != null -> academic +
                (if (nativeRoomCells) "('classroom-native'," else "('classroom',") + classroomQuery + "," + args + shared + ")"
            grades || curriculum -> academic + "(" + JSONObject.quote(kind) + ",null," + args + shared + ")"
            else -> scheduleReader() + ".then(raw=>{if(!current()||raw.error)return raw;" +
                "state.resumeTimetable=async timetable=>{try{" +
                "const data=await " + academic + "('account-native',timetable," + args + shared + ");" +
                "state.result=data.error?data:{...data,...identity};" +
                "}catch{state.result={error:'读取教务数据失败'};}};return raw;})"
        }
        val identity = academic + "(" + JSONObject.quote(identityKind) + ",null," + args + shared + ")"
        val debugPrelude = if (debugLogging && !nativeSchedule) "window.__nynuDebug=true;" else ""
        val prelude = "((state,current)=>{" + debugPrelude +
            "const __nynuAcademicReader=(" + academicReader + ");" +
            "const __nynuAcademicReadContext={};"
        val suffix = "})"
        return if (!nativeSchedule && (grades || curriculum)) {
            prelude + "Promise.all([" + identity + "," + load + "]).then(function(r){" +
                "var identity=r[0],data=r[1];" +
                "if(identity&&identity.error){state.result=identity;return;}" +
                "state.identity=identity;state.result=data;" +
                "}).catch(()=>state.result={error:'读取教务数据失败'});void 0" + suffix
        } else {
            prelude + identity +
                ".then(identity=>{if(!current())return null;if(identity.error)return identity;state.identity=identity;return " +
                load + ";})" +
                ".then(v=>state.result=v).catch(()=>state.result={error:'读取教务数据失败'});void 0" + suffix
        }
    }
}
