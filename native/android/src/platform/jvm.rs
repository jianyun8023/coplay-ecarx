use jni_sys::{
    jbyteArray, jclass, jint, jmethodID, jobject, jsize, jstring, jvalue, JNIEnv, JavaVM,
    JavaVMAttachArgs, JNI_OK, JNI_VERSION_1_6,
};
use std::ffi::{CStr, CString};
use std::ptr::null_mut;
use std::sync::atomic::{AtomicPtr, Ordering};

static VM: AtomicPtr<JavaVM> = AtomicPtr::new(null_mut());

#[no_mangle]
pub unsafe extern "system" fn JNI_OnLoad(
    vm: *mut JavaVM,
    _reserved: *mut std::ffi::c_void,
) -> jint {
    VM.store(vm, Ordering::Release);
    JNI_VERSION_1_6
}

pub(crate) enum MethodLookup<'a> {
    ClearException(&'a str, &'a str),
    PreserveException(&'a CStr, &'a CStr),
    Static(&'a CStr, &'a CStr),
}

impl<'a> From<(&'a str, &'a str)> for MethodLookup<'a> {
    fn from((name, signature): (&'a str, &'a str)) -> Self {
        Self::ClearException(name, signature)
    }
}

#[derive(Clone, Copy)]
pub struct Env(pub *mut JNIEnv);

impl Env {
    #[inline]
    unsafe fn f(&self) -> &jni_sys::JNINativeInterface_ {
        unsafe { &**self.0 }
    }

    pub fn clear_exception(&self) -> bool {
        unsafe {
            if (self.f().ExceptionCheck.unwrap())(self.0) != 0 {
                (self.f().ExceptionDescribe.unwrap())(self.0);
                (self.f().ExceptionClear.unwrap())(self.0);
                true
            } else {
                false
            }
        }
    }

    pub fn throw_illegal_state(&self, message: &str) {
        unsafe {
            let f = self.f();
            if (f.ExceptionCheck.unwrap())(self.0) != 0 {
                return;
            }
            let class = (f.FindClass.unwrap())(self.0, c"java/lang/IllegalStateException".as_ptr());
            if class.is_null() {
                return;
            }
            let message = CString::new(message).unwrap();
            (f.ThrowNew.unwrap())(self.0, class, message.as_ptr());
            (f.DeleteLocalRef.unwrap())(self.0, class);
        }
    }

    pub fn object_class(&self, obj: jobject) -> jclass {
        unsafe { (self.f().GetObjectClass.unwrap())(self.0, obj) }
    }

    pub(crate) fn method<'a>(
        &self,
        class: jclass,
        member: impl Into<MethodLookup<'a>>,
    ) -> jmethodID {
        let lookup = |name: &CStr, signature: &CStr| unsafe {
            (self.f().GetMethodID.unwrap())(self.0, class, name.as_ptr(), signature.as_ptr())
        };
        match member.into() {
            MethodLookup::ClearException(name, signature) => {
                let (name, signature) = (
                    CString::new(name).unwrap(),
                    CString::new(signature).unwrap(),
                );
                let id = lookup(&name, &signature);
                self.clear_exception();
                id
            }
            MethodLookup::PreserveException(name, signature) => lookup(name, signature),
            MethodLookup::Static(name, signature) => unsafe {
                (self.f().GetStaticMethodID.unwrap())(
                    self.0,
                    class,
                    name.as_ptr(),
                    signature.as_ptr(),
                )
            },
        }
    }

    pub fn new_global(&self, obj: jobject) -> jobject {
        unsafe { (self.f().NewGlobalRef.unwrap())(self.0, obj) }
    }

    pub fn delete_global(&self, obj: jobject) {
        if !obj.is_null() {
            unsafe { (self.f().DeleteGlobalRef.unwrap())(self.0, obj) }
        }
    }

    pub fn delete_local(&self, obj: jobject) {
        if !obj.is_null() {
            unsafe { (self.f().DeleteLocalRef.unwrap())(self.0, obj) }
        }
    }

    pub fn call_void(&self, obj: jobject, method: jmethodID, args: &[jvalue]) {
        unsafe { (self.f().CallVoidMethodA.unwrap())(self.0, obj, method, args.as_ptr()) };
        self.clear_exception();
    }

    pub fn string(&self, text: &str) -> jstring {
        let c = CString::new(text.replace('\0', "")).unwrap();
        unsafe { (self.f().NewStringUTF.unwrap())(self.0, c.as_ptr()) }
    }

    pub fn byte_array(&self, bytes: &[u8]) -> jbyteArray {
        unsafe {
            let array = (self.f().NewByteArray.unwrap())(self.0, bytes.len() as jsize);
            if !array.is_null() {
                (self.f().SetByteArrayRegion.unwrap())(
                    self.0,
                    array,
                    0,
                    bytes.len() as jsize,
                    bytes.as_ptr() as *const i8,
                );
            }
            self.clear_exception();
            array
        }
    }

    pub fn array_len(&self, array: jbyteArray) -> usize {
        unsafe { (self.f().GetArrayLength.unwrap())(self.0, array) as usize }
    }

    pub fn read_array(&self, array: jbyteArray, offset: usize, out: &mut [u8]) -> bool {
        unsafe {
            (self.f().GetByteArrayRegion.unwrap())(
                self.0,
                array,
                offset as jsize,
                out.len() as jsize,
                out.as_mut_ptr() as *mut i8,
            );
        }
        !self.clear_exception()
    }

    pub fn write_array(&self, array: jbyteArray, offset: usize, bytes: &[u8]) -> bool {
        unsafe {
            (self.f().SetByteArrayRegion.unwrap())(
                self.0,
                array,
                offset as jsize,
                bytes.len() as jsize,
                bytes.as_ptr() as *const i8,
            );
        }
        !self.clear_exception()
    }

    pub fn direct_buffer(&self, buffer: jobject) -> Option<(*mut u8, usize)> {
        if buffer.is_null() {
            return None;
        }
        unsafe {
            let address = (self.f().GetDirectBufferAddress.unwrap())(self.0, buffer) as *mut u8;
            let capacity = (self.f().GetDirectBufferCapacity.unwrap())(self.0, buffer);
            if address.is_null() || capacity < 0 {
                None
            } else {
                Some((address, capacity as usize))
            }
        }
    }

    pub fn set_thread_priority(&self, priority: jint) {
        unsafe {
            let class = (self.f().FindClass.unwrap())(self.0, c"android/os/Process".as_ptr());
            if self.clear_exception() || class.is_null() {
                return;
            }
            let method = jni_member!(
                static_method,
                "android/os/Process",
                c"setThreadPriority",
                c"(I)V",
                self.f().GetStaticMethodID.unwrap(),
                self.0,
                class,
            );
            if !self.clear_exception() && !method.is_null() {
                let args = [jvalue { i: priority }];
                (self.f().CallStaticVoidMethodA.unwrap())(self.0, class, method, args.as_ptr());
                self.clear_exception();
            }
            self.delete_local(class);
        }
    }
}

pub struct Attached {
    pub env: Env,
}

impl Attached {
    pub fn current(name: &str) -> Option<Attached> {
        let vm = VM.load(Ordering::Acquire);
        if vm.is_null() {
            return None;
        }
        let name = CString::new(name).ok()?;
        let mut args = JavaVMAttachArgs {
            version: JNI_VERSION_1_6,
            name: name.as_ptr() as *mut _,
            group: null_mut(),
        };
        let mut env: *mut JNIEnv = null_mut();
        let result = unsafe {
            ((**vm).AttachCurrentThreadAsDaemon.unwrap())(
                vm,
                &mut env as *mut _ as *mut _,
                &mut args as *mut _ as *mut _,
            )
        };
        if result != JNI_OK || env.is_null() {
            None
        } else {
            Some(Attached { env: Env(env) })
        }
    }
}

impl Drop for Attached {
    fn drop(&mut self) {
        let vm = VM.load(Ordering::Acquire);
        if !vm.is_null() {
            unsafe { ((**vm).DetachCurrentThread.unwrap())(vm) };
        }
    }
}
