#!/bin/bash
# Trash.check's cross-device test (same_device) lstat()s the nearest EXISTING ancestor of a
# trash root that does not exist yet; when that ancestor is a symlink onto another filesystem,
# lstat reads the link's own device, so WTA-TRASH-CROSS-DEVICE is not raised. The act then
# fails with EXDEV half-way (refs and registrations moved, the checkout not) - as R2C-E2.
# Needs a second filesystem: a scratch disk image mounted at $S/mnt.
source /private/tmp/claude-501/s/781985507452/scratchpad/review2c-engine/repros/env.sh
mount | grep -q "$S/mnt" || { [ -f $S/xdev.dmg ] || hdiutil create -size 20m -fs HFS+ -volname wtatest -quiet $S/xdev.dmg; mkdir -p $S/mnt; hdiutil attach -nobrowse -mountpoint $S/mnt $S/xdev.dmg -quiet; }
R=$S/e5; rm -rf $R $S/mnt/e5; mkdir -p $R $S/mnt/e5; cd $R
ln -s $S/mnt/e5 $R/other-disk
mkupstream up
wta add --store-root $R/stores --url $R/up --home-id h1 --path $R/H/wt >/dev/null
wta add --store-root $R/stores --url $R/up --home-id h2 --path $R/H2/wt >/dev/null
git -C H/wt commit -q --allow-empty -m w; git -C H/wt push -q $R/up HEAD:refs/heads/h1
echo "--- control, trash root that exists on the other disk:"; mkdir -p $S/mnt/e5/exists
wta release --checkout $R/H/wt --trash-root $R/other-disk/exists | j
echo "--- trash root not yet existing, under the symlink:"
wta release --checkout $R/H/wt --trash-root $R/other-disk/tr | j
git -C $R/H/wt rev-parse HEAD >/dev/null 2>&1 || { echo "LOST: $R/H/wt left on disk but broken; its branch and record already acted on (partial act, cross-device check bypassed)"; exit 1; }
