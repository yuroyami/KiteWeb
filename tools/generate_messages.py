# Writes kiteweb-protocol/src/.../protocol/Messages.kt from kiteweb-protocol/messages.txt, so that no field is forgotten on one side.
#   python3 tools/generate_messages.py kiteweb-protocol/messages.txt <Messages.kt>
T={'Int':('int','int'),'Long':('long','long'),'Double':('double','double'),'Float':('float','float'),'Boolean':('flag','flag'),'String':('text','text'),'String?':('textOrNull','textOrNull'),'ByteArray':('bytes','bytes'),
'IntArray':('ints','ints'),'FloatArray':('floats','floats'),'Headers':('pairs','pairs'),'Texts':('texts','texts')}
import re,sys
src=open(sys.argv[1]).read(); out=[]
groups=re.split(r'^== (\w+) (.*)$',src,flags=re.M)[1:]
o='''package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

// The two directions. Each message says in one line what it asks or tells. The number of a message is its place in [decode].

/** What both directions share. */
@InternalKiteWebApi
public sealed interface Message {
    public fun encode(to: ByteWriter)

    /** The message as bytes: its number and its fields. */
    public fun toBytes(): ByteArray = ByteWriter().also { encode(it) }.toByteArray()
}
'''
for g in range(0,len(groups),3):
    name,doc,body=groups[g:g+3]
    ms=[]
    for block in re.findall(r'^(\w+)\((.*?)\)\s*(?:# (.*))?$',body,flags=re.M): ms.append(block)
    o+=f'\n/** {doc} */\n@InternalKiteWebApi\npublic sealed interface {name} : Message {{\n'
    for i,(n,fs,d) in enumerate(ms):
        fields=[f.strip().split(':') for f in fs.split(',')] if fs.strip() else []
        kt=lambda t:{'Headers':'List<Pair<String, String>>','Texts':'List<String>','Bytes?':'ByteArray?'}.get(t.strip(),t.strip())
        o+=f'\n    /** {d} */\n' if d else '\n'
        o+='    @InternalKiteWebApi\n'
        if fields: o+=f"    public class {n}("+', '.join(f'public val {a.strip()}: {kt(t)}' for a,t in fields)+f') : {name} {{\n'
        else: o+=f'    public class {n} : {name} {{\n'
        o+='        override fun encode(to: ByteWriter) {\n'+f'            to.byte({i})\n'
        for a,t in fields:
            t=t.strip(); a=a.strip()
            if t=='Bytes?': o+=f'            to.flag({a} != null); if ({a} != null) to.bytes({a})\n'
            else: o+=f'            to.{T[t][0]}({a})\n'
        o+='        }\n    }\n'
    o+=f'''
    @InternalKiteWebApi
    public companion object {{
        /** Reads one message. Throws [ProtocolException] for anything else. */
        public fun decode(bytes: ByteArray): {name} {{
            val from = ByteReader(bytes)
            val message = when (val number = from.byte()) {{
'''
    for i,(n,fs,d) in enumerate(ms):
        fields=[f.strip().split(':') for f in fs.split(',')] if fs.strip() else []
        r=lambda t: '(if (from.flag()) from.bytes() else null)' if t.strip()=='Bytes?' else f'from.{T[t.strip()][1]}()'
        o+=f"                {i} -> {n}("+', '.join(r(t) for a,t in fields)+')\n'
    o+=f'''                else -> throw ProtocolException("no message $number")
            }}
            if (!from.isAtEnd) throw ProtocolException("a message is too long")
            return message
        }}
    }}
}}
'''
open(sys.argv[2],'w').write(o)
