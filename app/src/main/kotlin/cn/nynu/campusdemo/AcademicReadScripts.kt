package cn.nynu.campusdemo

import org.json.JSONObject

/** Builds the existing in-page reader expressions only. Does not authenticate or navigate a page. */
internal object AcademicReadScripts {
    @JvmStatic
    fun build(academicReader: String, scheduleReader: () -> String, requestedAccount: String,
              kind: String, nativeSchedule: Boolean, sessionOnly: Boolean, grades: Boolean,
              curriculum: Boolean, classroomQuery: JSONObject?, debugLogging: Boolean): String {
        val args = JSONObject.quote(requestedAccount)
        val academic = "($academicReader)"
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
                (if (nativeRoomCells) "('classroom-native'," else "('classroom',") + classroomQuery + "," + args + ")"
            grades || curriculum -> academic + "(" + JSONObject.quote(kind) + ",null," + args + ")"
            else -> scheduleReader() + ".then(async schedule=>{if(schedule.error)return schedule;" +
                "const data=await " + academic +
                (if (nativeSchedule) "('account-native',schedule," else "('account',schedule,") + args + ");" +
                (if (nativeSchedule) "return data.error?data:{...schedule,...data,...identity};})"
                 else "return data.error?data:{...schedule,...data};})")
        }
        val identity = academic + "(" + JSONObject.quote(identityKind) + ",null," + args + ")"
        val debugPrelude = if (debugLogging && !nativeSchedule) "window.__nynuDebug=true;" else ""
        val prelude = debugPrelude + "window.__nynuData=null;window.__nynuIdentity=null;"
        return if (!nativeSchedule && (grades || curriculum)) {
            prelude + "Promise.all([" + identity + "," + load + "]).then(function(r){" +
                "var identity=r[0],data=r[1];" +
                "if(identity&&identity.error){window.__nynuData=identity;return;}" +
                "window.__nynuIdentity=identity;window.__nynuData=data;" +
                "}).catch(()=>window.__nynuData={error:'读取教务数据失败'});void 0"
        } else {
            prelude + identity +
                ".then(identity=>{if(identity.error)return identity;window.__nynuIdentity=identity;return " + load + ";})" +
                ".then(v=>window.__nynuData=v).catch(()=>window.__nynuData={error:'读取教务数据失败'});void 0"
        }
    }
}
