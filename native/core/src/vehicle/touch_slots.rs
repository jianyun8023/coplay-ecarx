use crate::vehicle::hid::{touch_report, Contact};

pub struct TouchSlots {
    slots: usize,
    pointers: Vec<Option<i32>>,
    held: Vec<Option<Contact>>,
}

impl TouchSlots {
    pub fn new(slots: usize) -> TouchSlots {
        TouchSlots {
            slots,
            pointers: vec![None; slots],
            held: vec![None; slots],
        }
    }

    fn assign(&mut self, contacts: &[Contact]) -> Vec<Contact> {
        let mut report: Vec<Option<Contact>> = vec![None; self.slots];
        for contact in contacts {
            let existing = self
                .pointers
                .iter()
                .position(|pointer| *pointer == Some(contact.id));
            let slot = existing.or_else(|| {
                if contact.down {
                    self.pointers.iter().position(Option::is_none)
                } else {
                    None
                }
            });
            let Some(slot) = slot else { continue };
            self.pointers[slot] = Some(contact.id);
            report[slot] = Some(Contact {
                id: slot as i32,
                x: contact.x,
                y: contact.y,
                down: contact.down,
            });
        }
        for (slot, entry) in report.iter_mut().enumerate() {
            if entry.is_none() {
                *entry = self.held[slot].map(|held| Contact {
                    down: false,
                    ..held
                });
            }
            match *entry {
                Some(sent) if sent.down => self.held[slot] = Some(sent),
                _ => {
                    self.held[slot] = None;
                    self.pointers[slot] = None;
                }
            }
        }
        report.into_iter().flatten().collect()
    }
}

pub fn assign_report(
    slots: &mut TouchSlots,
    contacts: &[Contact],
    width: f64,
    height: f64,
) -> [u8; 12] {
    let scaled: Vec<Contact> = slots
        .assign(contacts)
        .into_iter()
        .map(|contact| Contact {
            x: contact.x * width,
            y: contact.y * height,
            ..contact
        })
        .collect();
    touch_report(&scaled)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn c(id: i32, x: f64, y: f64, down: bool) -> Contact {
        Contact { id, x, y, down }
    }

    #[test]
    fn a_finger_keeps_its_slot_while_the_other_pointer_index_changes() {
        let mut slots = TouchSlots::new(2);
        assert_eq!(
            slots
                .assign(&[c(7, 0.1, 0.2, true), c(9, 0.3, 0.4, true)])
                .iter()
                .map(|v| v.id)
                .collect::<Vec<_>>(),
            vec![0, 1]
        );
        let now = slots.assign(&[c(7, 0.11, 0.21, true)]);
        assert_eq!(now.len(), 2);
        assert_eq!((now[0].id, now[0].down), (0, true));
        assert_eq!(
            (now[1].id, now[1].down),
            (1, false),
            "the lifted finger is released where it last was"
        );
        assert_eq!((now[1].x, now[1].y), (0.3, 0.4));
    }

    #[test]
    fn empty_and_extra_fingers_release_every_slot_and_stay_within_the_report() {
        let mut slots = TouchSlots::new(2);
        slots.assign(&[c(1, 0.0, 0.0, true)]);
        assert_eq!(
            slots.assign(&[]),
            vec![Contact {
                id: 0,
                x: 0.0,
                y: 0.0,
                down: false
            }]
        );
        let only_two = slots.assign(&[
            c(1, 0.1, 0.1, true),
            c(2, 0.2, 0.2, true),
            c(3, 0.3, 0.3, true),
        ]);
        assert_eq!(only_two.len(), 2);
        let released = slots.assign(&[c(3, 0.3, 0.3, true)]);
        assert_eq!(released.len(), 2);
        assert!(released.iter().all(|contact| !contact.down));
    }

    #[test]
    fn report_scales_normalized_coordinates_and_reuses_the_hid_encoder() {
        let mut slots = TouchSlots::new(2);
        let report = assign_report(&mut slots, &[c(0, 0.5, 0.25, true)], 1920.0, 1080.0);
        assert_eq!(report, [0, 1, 0xc0, 0x03, 0x0e, 0x01, 1, 0, 0, 0, 0, 0]);
    }
}
