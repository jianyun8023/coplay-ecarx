use crate::platform::jvm::{Env, MethodLookup};
use jni_sys::{jclass, jfieldID, jmethodID, JNIEnv};
use std::ffi::CStr;

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum BufferInfoField {
    Size,
    Offset,
    Flags,
}

impl BufferInfoField {
    unsafe fn lookup(self, env: *mut JNIEnv, class: jclass) -> jfieldID {
        let f = &**env;
        match self {
            Self::Size => jni_member!(
                field,
                "android/media/MediaCodec$BufferInfo",
                c"size",
                c"I",
                f.GetFieldID.unwrap(),
                env,
                class
            ),
            Self::Offset => jni_member!(
                field,
                "android/media/MediaCodec$BufferInfo",
                c"offset",
                c"I",
                f.GetFieldID.unwrap(),
                env,
                class
            ),
            Self::Flags => jni_member!(
                field,
                "android/media/MediaCodec$BufferInfo",
                c"flags",
                c"I",
                f.GetFieldID.unwrap(),
                env,
                class
            ),
        }
    }
}

#[derive(Default)]
pub(super) struct Members {
    classes: Vec<ClassMembers>,
}

struct ClassMembers {
    class: jclass,
    methods: Vec<(&'static CStr, &'static CStr, jmethodID)>,
    fields: Vec<(BufferInfoField, jfieldID)>,
}

impl Members {
    unsafe fn class(&mut self, env: *mut JNIEnv, class: jclass) -> Option<&mut ClassMembers> {
        let f = &**env;
        let index = self
            .classes
            .iter()
            .position(|entry| (f.IsSameObject.unwrap())(env, entry.class, class) != 0);
        let index = match index {
            Some(index) => index,
            None => {
                let global = (f.NewGlobalRef.unwrap())(env, class);
                if global.is_null() {
                    return None;
                }
                self.classes.push(ClassMembers {
                    class: global,
                    methods: Vec::new(),
                    fields: Vec::new(),
                });
                self.classes.len() - 1
            }
        };
        Some(&mut self.classes[index])
    }

    pub(super) unsafe fn method(
        &mut self,
        env: *mut JNIEnv,
        class: jclass,
        (name, signature): (&'static CStr, &'static CStr),
    ) -> Option<jmethodID> {
        let entry = self.class(env, class)?;
        if let Some((_, _, id)) = entry
            .methods
            .iter()
            .find(|(n, s, _)| *n == name && *s == signature)
        {
            return Some(*id);
        }
        let id = Env(env).method(class, MethodLookup::PreserveException(name, signature));
        if id.is_null() {
            return None;
        }
        entry.methods.push((name, signature, id));
        Some(id)
    }

    pub(super) unsafe fn field(
        &mut self,
        env: *mut JNIEnv,
        class: jclass,
        field: BufferInfoField,
    ) -> Option<jfieldID> {
        let entry = self.class(env, class)?;
        if let Some((_, id)) = entry.fields.iter().find(|(key, _)| *key == field) {
            return Some(*id);
        }
        let id = field.lookup(env, class);
        if id.is_null() {
            return None;
        }
        entry.fields.push((field, id));
        Some(id)
    }

    pub(super) unsafe fn clear(&mut self, env: *mut JNIEnv) {
        for entry in self.classes.drain(..) {
            ((**env).DeleteGlobalRef.unwrap())(env, entry.class);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use jni_sys::{jboolean, jobject, JNINativeInterface_};
    use std::ptr::null_mut;
    use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

    #[test]
    fn only_successful_member_ids_are_cached_per_class_and_global_references_are_released() {
        static FAIL_LOOKUP: AtomicBool = AtomicBool::new(false);
        static LOOKUPS: AtomicUsize = AtomicUsize::new(0);
        static REFERENCES: AtomicUsize = AtomicUsize::new(0);
        unsafe extern "system" fn same(_: *mut JNIEnv, a: jobject, b: jobject) -> jboolean {
            (a == b) as jboolean
        }
        unsafe extern "system" fn global(_: *mut JNIEnv, class: jobject) -> jobject {
            REFERENCES.fetch_add(1, Ordering::Relaxed);
            class
        }
        unsafe extern "system" fn delete(_: *mut JNIEnv, _: jobject) {
            REFERENCES.fetch_sub(1, Ordering::Relaxed);
        }
        unsafe extern "system" fn method(
            _: *mut JNIEnv,
            class: jclass,
            _: *const std::ffi::c_char,
            _: *const std::ffi::c_char,
        ) -> jmethodID {
            LOOKUPS.fetch_add(1, Ordering::Relaxed);
            if FAIL_LOOKUP.load(Ordering::Relaxed) {
                null_mut()
            } else {
                class.cast()
            }
        }
        unsafe extern "system" fn field(
            _: *mut JNIEnv,
            class: jclass,
            _: *const std::ffi::c_char,
            _: *const std::ffi::c_char,
        ) -> jfieldID {
            LOOKUPS.fetch_add(1, Ordering::Relaxed);
            if FAIL_LOOKUP.load(Ordering::Relaxed) {
                null_mut()
            } else {
                class.cast()
            }
        }
        let functions = JNINativeInterface_ {
            IsSameObject: Some(same),
            NewGlobalRef: Some(global),
            DeleteGlobalRef: Some(delete),
            GetMethodID: Some(method),
            GetFieldID: Some(field),
            ..unsafe { std::mem::zeroed() }
        };
        let mut env = &functions as JNIEnv;
        let mut cache = Members::default();
        FAIL_LOOKUP.store(true, Ordering::Relaxed);
        let class = 1usize as jclass;
        unsafe {
            assert_eq!(cache.method(&mut env, class, (c"run", c"()V")), None);
            assert_eq!(cache.field(&mut env, class, BufferInfoField::Size), None);
        }
        assert_eq!(REFERENCES.load(Ordering::Relaxed), 1);
        FAIL_LOOKUP.store(false, Ordering::Relaxed);
        for _ in 0..3 {
            for id in [1usize, 2] {
                let class = id as jclass;
                unsafe {
                    assert_eq!(
                        cache.method(&mut env, class, (c"run", c"()V")),
                        Some(class.cast())
                    );
                    assert_eq!(
                        cache.field(&mut env, class, BufferInfoField::Size),
                        Some(class.cast())
                    );
                }
            }
        }
        assert_eq!(LOOKUPS.load(Ordering::Relaxed), 6);
        assert_eq!(REFERENCES.load(Ordering::Relaxed), 2);
        unsafe {
            cache.clear(&mut env);
            cache.clear(&mut env);
        }
        assert_eq!(REFERENCES.load(Ordering::Relaxed), 0);
    }
}
