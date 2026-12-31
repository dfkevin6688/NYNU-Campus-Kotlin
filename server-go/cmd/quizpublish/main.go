// Command quizpublish validates, publishes, activates and rolls back quiz
// question-bank releases stored under NYNU_QUIZ_DIR (or -root).
package main

import (
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"

	"nynu-campus/server-go/internal/quiz"
)

const usage = `nynu-campus-quizpublish — 思政题库分发发布工具

用法:
  nynu-campus-quizpublish validate -source <题包目录>
      完整校验源题包（manifest.json + 每门课 <courseId>.json）：结构、sha256、
      题量/题型统计、逐题答案形态；失败不改变任何已发布内容。

  nynu-campus-quizpublish publish -source <题包目录> [-root <分发根目录>] [-activate=true]
      校验后写入 releases/<version>（先暂存目录校验再改名，版本目录不可变），
      默认随后原子切换 current；-activate=false 只暂存不切换。

  nynu-campus-quizpublish activate -version <版本> [-root <分发根目录>]
      将 current 原子切换到已发布的完整版本。

  nynu-campus-quizpublish rollback [-to <版本>] [-root <分发根目录>]
      回滚到 previous 记录的版本（或 -to 指定版本）；被替换的版本记为 previous。

  nynu-campus-quizpublish status [-root <分发根目录>]
      显示 current / previous 与已发布版本列表。

  nynu-campus-quizpublish verify [-root <分发根目录>]
      完整校验 current 指向的版本并打印统计。

-root 默认取环境变量 NYNU_QUIZ_DIR，未设置时为 data/quiz。
`

func main() {
	os.Exit(run(os.Args[1:], os.Stdout, os.Stderr))
}

func run(args []string, stdout, stderr io.Writer) int {
	if len(args) == 0 {
		fmt.Fprint(stderr, usage)
		return 2
	}
	command, rest := args[0], args[1:]
	var err error
	switch command {
	case "validate":
		err = runValidate(rest, stdout)
	case "publish":
		err = runPublish(rest, stdout)
	case "activate":
		err = runActivate(rest, stdout)
	case "rollback":
		err = runRollback(rest, stdout)
	case "status":
		err = runStatus(rest, stdout)
	case "verify":
		err = runVerify(rest, stdout)
	case "help", "-h", "--help":
		fmt.Fprint(stdout, usage)
		return 0
	default:
		fmt.Fprintf(stderr, "unknown command %q\n\n%s", command, usage)
		return 2
	}
	if err != nil {
		fmt.Fprintln(stderr, "error:", err)
		return 1
	}
	return 0
}

func defaultRoot() string {
	if v := strings.TrimSpace(os.Getenv("NYNU_QUIZ_DIR")); v != "" {
		return v
	}
	return "data/quiz"
}

func newFlagSet(name string) *flag.FlagSet {
	fs := flag.NewFlagSet(name, flag.ContinueOnError)
	fs.SetOutput(io.Discard) // usage errors are returned and printed once by run
	return fs
}

func runValidate(args []string, out io.Writer) error {
	fs := newFlagSet("validate")
	source := fs.String("source", "", "源题包目录（manifest.json + <courseId>.json）")
	if err := fs.Parse(args); err != nil {
		return err
	}
	if strings.TrimSpace(*source) == "" {
		return errors.New("validate 需要 -source")
	}
	summary, err := quiz.ValidatePack(*source)
	if err != nil {
		return fmt.Errorf("%w: %v", quiz.ErrInvalidPack, err)
	}
	fmt.Fprintln(out, "valid pack:")
	printSummary(out, summary)
	return nil
}

func runPublish(args []string, out io.Writer) error {
	fs := newFlagSet("publish")
	source := fs.String("source", "", "源题包目录")
	root := fs.String("root", defaultRoot(), "分发根目录（NYNU_QUIZ_DIR）")
	activate := fs.Bool("activate", true, "发布后立即切换 current")
	if err := fs.Parse(args); err != nil {
		return err
	}
	if strings.TrimSpace(*source) == "" {
		return errors.New("publish 需要 -source")
	}
	summary, err := quiz.PublishPack(*root, *source, *activate)
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "published release %s under %s\n", summary.Version, *root)
	printSummary(out, summary)
	status, err := quiz.Inspect(*root)
	if err != nil {
		return err
	}
	if *activate {
		fmt.Fprintf(out, "current -> %s (previous: %s)\n", status.Current, orNone(status.Previous))
	} else {
		fmt.Fprintf(out, "staged only, current remains %s; run activate -version %s to switch\n",
			orNone(status.Current), summary.Version)
	}
	return nil
}

func runActivate(args []string, out io.Writer) error {
	fs := newFlagSet("activate")
	root := fs.String("root", defaultRoot(), "分发根目录（NYNU_QUIZ_DIR）")
	version := fs.String("version", "", "要激活的已发布版本")
	if err := fs.Parse(args); err != nil {
		return err
	}
	if strings.TrimSpace(*version) == "" {
		return errors.New("activate 需要 -version")
	}
	if err := quiz.ActivateRelease(*root, *version); err != nil {
		return err
	}
	status, _ := quiz.Inspect(*root)
	fmt.Fprintf(out, "current -> %s (previous: %s)\n", status.Current, orNone(status.Previous))
	return nil
}

func runRollback(args []string, out io.Writer) error {
	fs := newFlagSet("rollback")
	root := fs.String("root", defaultRoot(), "分发根目录（NYNU_QUIZ_DIR）")
	to := fs.String("to", "", "目标版本；省略时使用 previous")
	if err := fs.Parse(args); err != nil {
		return err
	}
	current, err := quiz.Rollback(*root, *to)
	if err != nil {
		return err
	}
	status, _ := quiz.Inspect(*root)
	fmt.Fprintf(out, "rolled back: current -> %s (previous: %s)\n", current, orNone(status.Previous))
	return nil
}

func runStatus(args []string, out io.Writer) error {
	fs := newFlagSet("status")
	root := fs.String("root", defaultRoot(), "分发根目录（NYNU_QUIZ_DIR）")
	if err := fs.Parse(args); err != nil {
		return err
	}
	status, err := quiz.Inspect(*root)
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "root: %s\ncurrent: %s\nprevious: %s\n", status.Root, orNone(status.Current), orNone(status.Previous))
	if len(status.Releases) == 0 {
		fmt.Fprintln(out, "releases: (none)")
		return nil
	}
	fmt.Fprintln(out, "releases:")
	for _, version := range status.Releases {
		marker := " "
		switch version {
		case status.Current:
			marker = "*"
		case status.Previous:
			marker = "-"
		}
		fmt.Fprintf(out, "  %s %s\n", marker, version)
	}
	return nil
}

func runVerify(args []string, out io.Writer) error {
	fs := newFlagSet("verify")
	root := fs.String("root", defaultRoot(), "分发根目录（NYNU_QUIZ_DIR）")
	if err := fs.Parse(args); err != nil {
		return err
	}
	summary, err := quiz.VerifyActive(*root)
	if err != nil {
		return err
	}
	fmt.Fprintf(out, "active release is valid:\n")
	printSummary(out, summary)
	return nil
}

func printSummary(out io.Writer, s quiz.PackSummary) {
	fmt.Fprintf(out, "  version: %s\n", s.Version)
	fmt.Fprintf(out, "  total questions: %d (single=%d multiple=%d judgment=%d fill=%d, withExplanation=%d)\n",
		s.Total, s.ByType["single"], s.ByType["multiple"], s.ByType["judgment"], s.ByType["fill"], s.WithExplanation)
	for _, c := range s.Courses {
		fmt.Fprintf(out, "  - %-10s %-30s questions=%-5d bytes=%-8d sha256=%s\n",
			c.ID, c.Title, c.Questions, c.Bytes, c.SHA256)
	}
}

func orNone(v string) string {
	if v == "" {
		return "(none)"
	}
	return v
}
