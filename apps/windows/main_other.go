//go:build !windows

package main

import "fmt"

// 이 앱은 윈도우용이에요. 다른 곳에서는 시험(go test)만 돌린다.
func main() { fmt.Println("폰 서랍 PC 앱은 윈도우에서 실행돼요") }
