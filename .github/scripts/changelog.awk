# Turns a list of changes into the groups the Filezy update box shows.
#
# Input  (stdin): list items, one per "- text" (a wrapped item continues on indented lines). That is the format of
#                 CHANGES.md and of commit messages ("- subject" plus any "- " lines of the message body).
# Output (stdout): the items grouped as
#                 #### New      (starts with new / add / support / feature ...)
#                 #### Fixes    (starts with fix / bug / repair ...)
#                 #### Changes  (everything else)
#                 Empty groups are left out. Nothing is printed when there are no items.
#
# Used by "Build Filezy CI" (what changed in this build) and "Make Release" (what is in this version).
function flush(   t, low, kind, lab) {
  if (cur == "") return
  t = cur
  cur = ""
  gsub(/[ \t]+/, " ", t)
  sub(/^ /, "", t)
  sub(/ $/, "", t)
  # "v0.27: ..." or "v0.27 - ..." in front of a commit message says nothing new
  sub(/^[vV][0-9]+(\.[0-9]+)*[ ]*[:-][ ]*/, "", t)
  low = tolower(t)
  kind = "Changes"
  if (low ~ /^(fix|fixes|fixed|bugfix|hotfix|bug|repair|repaired|resolve|resolved|patch|patched|crash)([^a-z]|$)/) {
    kind = "Fixes"
  } else if (low ~ /^(new|add|adds|added|feat|feature|support|supports|introduce|introduces|implement|implemented)([^a-z]|$)/) {
    kind = "New"
  }
  # a label such as "Fix: " or "New: " is dropped, the group already says it
  if (t ~ /^[A-Za-z]+: /) {
    lab = tolower(substr(t, 1, index(t, ":") - 1))
    if (lab ~ /^(fix|fixes|bug|new|add|feat|feature|change|changes|update)$/) {
      t = substr(t, index(t, ":") + 2)
    }
  }
  # the automatic message of the Filezy push screen tells nothing
  if (t == "" || tolower(t) ~ /via filezy$/) return
  t = toupper(substr(t, 1, 1)) substr(t, 2)
  count[kind]++
  item[kind, count[kind]] = t
}

/^[-*][ \t]+/ { flush(); cur = $0; sub(/^[-*][ \t]+/, "", cur); next }
/^[ \t]+[^ \t]/ { if (cur != "") cur = cur " " $0; next }
{ flush() }

END {
  flush()
  n = split("New Fixes Changes", order, " ")
  for (g = 1; g <= n; g++) {
    k = order[g]
    if (count[k] > 0) {
      print "#### " k
      for (i = 1; i <= count[k]; i++) print "- " item[k, i]
      print ""
    }
  }
}
