package dev.pal.android.helper

import android.content.*
import android.database.Cursor
import android.net.Uri
import android.os.*
import java.security.SecureRandom

class HelperProvider:ContentProvider() {
    companion object {
        @Volatile var shell:IPalShell?=null; private set
        private val owner=Binder()
        @Volatile private var nonce=""
        @Synchronized fun issueNonce():String = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.also { nonce=it }
    }
    @Synchronized override fun call(method:String,arg:String?,extras:Bundle?):Bundle? {
        if(method!="attach" || Binder.getCallingUid()!=2000 || nonce.isEmpty() || extras?.getString("nonce")!=nonce) return null
        val binder=extras.getBinder("shell") ?: return null
        val next=IPalShell.Stub.asInterface(binder)
        binder.linkToDeath({ if(shell===next) shell=null },0)
        nonce="";shell=next
        return Bundle().apply { putBinder("owner",owner) }
    }
    override fun onCreate()=true
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor?=null
    override fun getType(uri:Uri):String?=null
    override fun insert(uri:Uri,values:ContentValues?):Uri?=null
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
}
