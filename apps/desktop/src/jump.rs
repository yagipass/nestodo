use std::fmt::Display;

use chrono::{DateTime, Datelike, TimeZone, Utc};
use serde::Deserialize;
use unicode_segmentation::UnicodeSegmentation;

use crate::thread::{Via, clock_time, utc};
use crate::title::marks;

const EXCERPT_BEFORE: usize = 15;
const EXCERPT_LENGTH: usize = 50;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RecentKind {
    Created,
    Renamed,
    Completed,
    Reopened,
    Commented,
    CommentEdited,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct Recent {
    pub id: u64,
    pub kind: RecentKind,
    #[serde(deserialize_with = "utc")]
    pub at: DateTime<Utc>,
    pub via: Option<Via>,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize)]
pub struct CommentHit {
    pub id: u64,
    pub comment: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Group {
    Today,
    Yesterday,
    ThisWeek,
    Earlier,
}

impl Group {
    #[must_use]
    pub fn label(self) -> &'static str {
        match self {
            Group::Today => "Today",
            Group::Yesterday => "Yesterday",
            Group::ThisWeek => "This week",
            Group::Earlier => "Earlier",
        }
    }
}

impl Recent {
    #[must_use]
    pub fn by_claude(&self) -> bool {
        self.via == Some(Via::Mcp)
            && matches!(self.kind, RecentKind::Commented | RecentKind::CommentEdited)
    }

    #[must_use]
    pub fn verb(&self) -> &'static str {
        match (self.kind, self.by_claude()) {
            (RecentKind::Created, _) => "added",
            (RecentKind::Renamed, _) => "renamed",
            (RecentKind::Completed, _) => "completed",
            (RecentKind::Reopened, _) => "reopened",
            (RecentKind::Commented, false) => "commented",
            (RecentKind::Commented, true) => "Claude commented",
            (RecentKind::CommentEdited, false) => "edited a comment",
            (RecentKind::CommentEdited, true) => "Claude edited a comment",
        }
    }

    #[must_use]
    pub fn said<Tz: TimeZone>(&self, now: DateTime<Utc>, zone: &Tz, with_day: bool) -> String
    where
        Tz::Offset: Display,
    {
        let at = self.at.with_timezone(zone);
        let when = match (group_of(self.at, now, zone), with_day) {
            (Group::Today, true) => format!("today at {}", clock_time(self.at, zone)),
            (Group::Yesterday, true) => format!("yesterday at {}", clock_time(self.at, zone)),
            (Group::Today | Group::Yesterday, false) => format!("at {}", clock_time(self.at, zone)),
            (Group::ThisWeek, _) => format!("on {}", at.format("%A")),
            (Group::Earlier, _) if at.year() == now.with_timezone(zone).year() => {
                format!("on {}", at.format("%b %-d"))
            }
            (Group::Earlier, _) => format!("on {}", at.format("%b %-d, %Y")),
        };
        format!("{} {when}", self.verb())
    }
}

#[must_use]
pub fn group_of<Tz: TimeZone>(at: DateTime<Utc>, now: DateTime<Utc>, zone: &Tz) -> Group {
    let today = now.with_timezone(zone).date_naive();
    let day = at.with_timezone(zone).date_naive();
    match (today - day).num_days() {
        ..=0 => Group::Today,
        1 => Group::Yesterday,
        2..=6 => Group::ThisWeek,
        _ => Group::Earlier,
    }
}

#[must_use]
pub fn by_group<'a, Tz: TimeZone>(
    recent: impl IntoIterator<Item = &'a Recent>,
    now: DateTime<Utc>,
    zone: &Tz,
) -> Vec<(Group, Vec<&'a Recent>)> {
    let mut groups: Vec<(Group, Vec<&'a Recent>)> = [
        Group::Today,
        Group::Yesterday,
        Group::ThisWeek,
        Group::Earlier,
    ]
    .into_iter()
    .map(|group| (group, Vec::new()))
    .collect();
    for item in recent {
        let group = group_of(item.at, now, zone);
        if let Some((_, items)) = groups.iter_mut().find(|(known, _)| *known == group) {
            items.push(item);
        }
    }
    groups.retain(|(_, items)| !items.is_empty());
    groups
}

#[must_use]
pub fn excerpt(comment: &str, query: &str) -> String {
    let flat = comment.split_whitespace().collect::<Vec<_>>().join(" ");
    let starts: Vec<usize> = flat.grapheme_indices(true).map(|(at, _)| at).collect();
    let count = starts.len();
    let grapheme_at = |byte: usize| starts.partition_point(|&start| start < byte);
    let (hit, hit_end) = marks(&flat, &[query.trim().to_owned()])
        .first()
        .map_or((0, 0), |range| {
            (grapheme_at(range.start), grapheme_at(range.end))
        });
    let start = hit.saturating_sub(EXCERPT_BEFORE);
    let end = (start + EXCERPT_LENGTH).max(hit_end).min(count);
    let byte = |grapheme: usize| starts.get(grapheme).copied().unwrap_or(flat.len());
    let mut body = &flat[byte(start)..byte(end)];
    let mut shown = String::new();
    if start > 0 {
        shown.push('\u{2026}');
        body = body.trim_start();
    }
    if end < count {
        body = body.trim_end();
    }
    shown.push_str(body);
    if end < count {
        shown.push('\u{2026}');
    }
    shown
}

#[cfg(test)]
mod tests {
    use chrono::FixedOffset;

    use super::*;

    fn tokyo() -> FixedOffset {
        FixedOffset::east_opt(9 * 3600).unwrap()
    }

    fn time(text: &str) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339(text)
            .unwrap()
            .with_timezone(&Utc)
    }

    const NOW: &str = "2026-12-10T15:00:00+09:00";

    fn recent(kind: RecentKind, at: &str, via: Option<Via>) -> Recent {
        Recent {
            id: 1,
            kind,
            at: time(at),
            via,
        }
    }

    fn said(kind: RecentKind, at: &str, via: Option<Via>, with_day: bool) -> String {
        recent(kind, at, via).said(time(NOW), &tokyo(), with_day)
    }

    #[test]
    fn reads_the_recent_list_with_or_without_milliseconds_and_who_commented() {
        let items: Vec<Recent> = serde_json::from_str(
            r#"[
                {"id":12,"kind":"commented","at":"2026-12-10T05:32:10.120Z","via":"mcp"},
                {"id":3,"kind":"comment_edited","at":"2026-12-10T05:00:00Z","via":"app"},
                {"id":7,"kind":"created","at":"2026-12-09T03:30:00Z","via":null}
            ]"#,
        )
        .unwrap();
        assert_eq!(
            items,
            [
                Recent {
                    id: 12,
                    kind: RecentKind::Commented,
                    at: time("2026-12-10T05:32:10.120Z"),
                    via: Some(Via::Mcp),
                },
                Recent {
                    id: 3,
                    kind: RecentKind::CommentEdited,
                    at: time("2026-12-10T05:00:00Z"),
                    via: Some(Via::App),
                },
                Recent {
                    id: 7,
                    kind: RecentKind::Created,
                    at: time("2026-12-09T03:30:00Z"),
                    via: None,
                },
            ]
        );
    }

    #[test]
    fn groups_by_the_local_calendar_day_not_by_the_last_24_hours() {
        let now = time(NOW);
        let group = |at: &str| group_of(time(at), now, &tokyo());
        assert_eq!(group("2026-12-10T00:10:00+09:00"), Group::Today);
        assert_eq!(group("2026-12-09T23:50:00+09:00"), Group::Yesterday);
        assert_eq!(group("2026-12-09T00:00:00+09:00"), Group::Yesterday);
        assert_eq!(group("2026-12-08T23:59:00+09:00"), Group::ThisWeek);
        assert_eq!(group("2026-12-04T00:00:00+09:00"), Group::ThisWeek);
        assert_eq!(group("2026-12-03T23:59:00+09:00"), Group::Earlier);
        assert_eq!(group("2026-12-09T16:00:00Z"), Group::Today);
    }

    #[test]
    fn keeps_the_servers_newest_first_order_inside_each_day_and_leaves_out_days_without_work() {
        let items = [
            Recent {
                id: 1,
                ..recent(RecentKind::Created, "2026-12-10T14:00:00+09:00", None)
            },
            Recent {
                id: 2,
                ..recent(RecentKind::Created, "2026-12-10T09:00:00+09:00", None)
            },
            Recent {
                id: 3,
                ..recent(RecentKind::Created, "2026-11-01T09:00:00+09:00", None)
            },
        ];
        let groups: Vec<(Group, Vec<u64>)> = by_group(&items, time(NOW), &tokyo())
            .into_iter()
            .map(|(group, items)| (group, items.iter().map(|item| item.id).collect()))
            .collect();
        assert_eq!(
            groups,
            [(Group::Today, vec![1, 2]), (Group::Earlier, vec![3])]
        );
    }

    #[test]
    fn says_what_was_done_with_the_time_of_day_for_today_and_yesterday_and_the_day_for_older_work()
    {
        assert_eq!(
            said(
                RecentKind::Commented,
                "2026-12-10T14:32:00+09:00",
                Some(Via::App),
                false
            ),
            "commented at 14:32"
        );
        assert_eq!(
            said(
                RecentKind::Created,
                "2026-12-09T09:05:00+09:00",
                None,
                false
            ),
            "added at 09:05"
        );
        assert_eq!(
            said(
                RecentKind::Renamed,
                "2026-12-08T16:40:00+09:00",
                None,
                false
            ),
            "renamed on Tuesday"
        );
        assert_eq!(
            said(
                RecentKind::Completed,
                "2026-12-05T10:00:00+09:00",
                None,
                false
            ),
            "completed on Saturday"
        );
        assert_eq!(
            said(
                RecentKind::Reopened,
                "2026-12-03T10:00:00+09:00",
                None,
                false
            ),
            "reopened on Dec 3"
        );
        assert_eq!(
            said(
                RecentKind::CommentEdited,
                "2025-12-03T10:00:00+09:00",
                Some(Via::App),
                false
            ),
            "edited a comment on Dec 3, 2025"
        );
    }

    #[test]
    fn names_the_day_too_in_search_results_where_there_is_no_day_heading_above_the_row() {
        assert_eq!(
            said(
                RecentKind::Commented,
                "2026-12-10T14:32:00+09:00",
                None,
                true
            ),
            "commented today at 14:32"
        );
        assert_eq!(
            said(RecentKind::Created, "2026-12-09T12:30:00+09:00", None, true),
            "added yesterday at 12:30"
        );
        assert_eq!(
            said(RecentKind::Renamed, "2026-12-08T16:40:00+09:00", None, true),
            "renamed on Tuesday"
        );
        assert_eq!(
            said(
                RecentKind::Commented,
                "2026-12-03T16:40:00+09:00",
                None,
                true
            ),
            "commented on Dec 3"
        );
    }

    #[test]
    fn credits_claude_only_for_comments_it_wrote_through_mcp() {
        let at = "2026-12-10T14:32:00+09:00";
        assert_eq!(
            said(RecentKind::Commented, at, Some(Via::Mcp), false),
            "Claude commented at 14:32"
        );
        assert_eq!(
            said(RecentKind::CommentEdited, at, Some(Via::Mcp), false),
            "Claude edited a comment at 14:32"
        );
        assert!(recent(RecentKind::Commented, at, Some(Via::Mcp)).by_claude());
        assert!(!recent(RecentKind::Commented, at, Some(Via::App)).by_claude());
        assert!(!recent(RecentKind::Created, at, Some(Via::Mcp)).by_claude());
    }

    #[test]
    fn shows_the_comment_around_the_first_match_with_a_little_before_it_so_the_match_is_read_in_context()
     {
        let comment = "Called the shop on Monday. They said the filter model XX-123 fits our fan and ships Friday.";
        assert_eq!(
            excerpt(comment, " xx-123 "),
            "\u{2026}e filter model XX-123 fits our fan and ships Frida\u{2026}"
        );
    }

    #[test]
    fn leaves_no_space_beside_an_ellipsis_when_the_cut_falls_between_words() {
        assert_eq!(
            excerpt(
                "Called the shop on Monday. They said the XX-123 filter fits our fan.",
                "xx-123"
            ),
            "\u{2026}They said the XX-123 filter fits our fan."
        );
    }

    #[test]
    fn starts_at_the_beginning_without_an_ellipsis_when_the_match_is_near_the_start() {
        assert_eq!(excerpt("Filter ordered.", "filter"), "Filter ordered.");
    }

    #[test]
    fn keeps_a_match_longer_than_the_excerpt_whole_so_it_can_be_highlighted() {
        let long = "x".repeat(60);
        let comment = format!("start {long} end of the comment");
        let shown = excerpt(&comment, &long);
        assert!(
            shown.starts_with("start ") && shown.contains(&long),
            "{shown}"
        );
        assert!(shown.ends_with('\u{2026}'));
    }

    #[test]
    fn puts_the_comment_on_one_line_and_counts_characters_not_bytes_so_japanese_is_cut_at_the_same_length()
     {
        let comment = "一行目\n\n型番 XX-123 のフィルターを注文。金曜に届く予定。ほかの部品も同じ店で探してみるつもりだが、在庫があるかどうかはまだわからない。";
        let shown = excerpt(comment, "金曜");
        assert!(!shown.contains('\n'));
        assert!(shown.starts_with("\u{2026}"), "{shown}");
        let body = shown.trim_matches('\u{2026}');
        assert_eq!(body.chars().count(), 50);
        assert_eq!(body.chars().position(|ch| ch == '金'), Some(15));
    }

    #[test]
    fn falls_back_to_the_start_of_the_comment_when_the_server_matched_it_differently() {
        assert_eq!(excerpt("Plain words only", "nothing"), "Plain words only");
    }
}
