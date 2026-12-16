use super::*;
use jni_sys::{JNIEnv, jclass, jint, jobject, jbyteArray, JavaVM, JNI_OK};
use std::ptr::null_mut;

#[no_mangle]
unsafe extern "system" fn Java_cn_myremote_InternetLink_open(env:*mut JNIEnv,_:jclass,ctx:jobject,data:jbyteArray,addresses:jbyteArray,local:jbyteArray)->jint {
    static INIT: OnceLock<bool>=OnceLock::new();
    let j=&**env;
    if addresses.is_null()||data.is_null()||ctx.is_null()||(j.GetArrayLength.unwrap())(env,data)!=64 {return 0}
    if !*INIT.get_or_init(|| {
        let mut vm:*mut JavaVM=null_mut();
        if (j.GetJavaVM.unwrap())(env,&mut vm)!=JNI_OK {return false}
        let app=(j.NewGlobalRef.unwrap())(env,ctx);
        if app.is_null(){return false}
        iroh::dns::install_android_jni_context(vm.cast(),app.cast());
        true
    }) {return 0}
    let mut secret=Zeroizing::new([0u8;64]);
    (j.GetByteArrayRegion.unwrap())(env,data,0,64,secret.as_mut_ptr().cast());
    if (j.ExceptionCheck.unwrap())(env)!=0{return 0}
    let count=(j.GetArrayLength.unwrap())(env,addresses);
    if !(16..=64).contains(&count){return 0}
    let mut raw=vec![0u8;count as usize];
    (j.GetByteArrayRegion.unwrap())(env,addresses,0,count,raw.as_mut_ptr().cast());
    if (j.ExceptionCheck.unwrap())(env)!=0{return 0}
    if local.is_null(){return start(&secret,false,&raw)}
    if (j.GetArrayLength.unwrap())(env,local)!=16{return 0}
    let mut addr=[0u8;16];
    (j.GetByteArrayRegion.unwrap())(env,local,0,16,addr.as_mut_ptr().cast());
    if (j.ExceptionCheck.unwrap())(env)!=0{return 0}
    let Some(bind)=public_v6(&addr) else{return 0};
    start_with_path(&secret,false,&raw,Some((bind,0)))
}
#[no_mangle]
extern "system" fn Java_cn_myremote_InternetLink_status(_: *mut JNIEnv,_:jclass,id:jint)->jint{mr_status(id)}
#[no_mangle]
extern "system" fn Java_cn_myremote_InternetLink_stop(_: *mut JNIEnv,_:jclass,id:jint){mr_stop(id)}
#[no_mangle]
unsafe extern "system" fn Java_cn_myremote_InternetLink_transfer(env:*mut JNIEnv,_:jclass,id:jint,
        data:jbyteArray,offset:jint,n:jint,ms:jint)->jint {
    let j=&**env;
    if data.is_null() || offset<0 || n<=0 || n as usize>MAX ||
        offset>(j.GetArrayLength.unwrap())(env,data)-n {return -1}
    // Never hold a Java critical section while a network operation blocks.
    let mut buffer=vec![0u8;n as usize];
    if ms==0 {
        (j.GetByteArrayRegion.unwrap())(env,data,offset,n,buffer.as_mut_ptr().cast());
        if (j.ExceptionCheck.unwrap())(env)!=0{return -1}
        write(id,&buffer)
    } else {
        let count=read(id,&mut buffer,ms);
        if count>0 {(j.SetByteArrayRegion.unwrap())(env,data,offset,count,buffer.as_ptr().cast());}
        count
    }
}
