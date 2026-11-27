use jni_sys::{jclass, jfieldID, jmethodID, JNIEnv};
use std::ffi::CStr;

#[derive(Default)]
pub(super) struct Members {
    classes: Vec<ClassMembers>,
}

struct ClassMembers {
    class: jclass,
    methods: Vec<(&'static CStr, &'static CStr, jmethodID)>,
    fields: Vec<(&'static CStr, &'static CStr, jfieldID)>,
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
        let id = ((**env).GetMethodID.unwrap())(env, class, name.as_ptr(), signature.as_ptr());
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
        (name, signature): (&'static CStr, &'static CStr),
    ) -> Option<jfieldID> {
        let entry = self.class(env, class)?;
        if let Some((_, _, id)) = entry
            .fields
            .iter()
            .find(|(n, s, _)| *n == name && *s == signature)
        {
            return Some(*id);
        }
        let id = ((**env).GetFieldID.unwrap())(env, class, name.as_ptr(), signature.as_ptr());
        if id.is_null() {
            return None;
        }
        entry.fields.push((name, signature, id));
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
    use std::sync::atomic::{AtomicUsize, Ordering};

    #[test]
    fn member_ids_are_cached_per_class_and_global_references_are_released() {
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
            class.cast()
        }
        unsafe extern "system" fn field(
            _: *mut JNIEnv,
            class: jclass,
            _: *const std::ffi::c_char,
            _: *const std::ffi::c_char,
        ) -> jfieldID {
            LOOKUPS.fetch_add(1, Ordering::Relaxed);
            class.cast()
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
        for _ in 0..3 {
            for id in [1usize, 2] {
                let class = id as jclass;
                unsafe {
                    assert_eq!(
                        cache.method(&mut env, class, (c"run", c"()V")),
                        Some(class.cast())
                    );
                    assert_eq!(
                        cache.field(&mut env, class, (c"size", c"I")),
                        Some(class.cast())
                    );
                }
            }
        }
        assert_eq!(LOOKUPS.load(Ordering::Relaxed), 4);
        assert_eq!(REFERENCES.load(Ordering::Relaxed), 2);
        unsafe {
            cache.clear(&mut env);
            cache.clear(&mut env);
        }
        assert_eq!(REFERENCES.load(Ordering::Relaxed), 0);
    }
}
