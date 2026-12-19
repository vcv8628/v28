package com.screenai.assistant.code

enum class Lang(
    val label: String, val ext: String, val mime: String, val template: String,
    /** Name prefix used to find the language on Judge0. */ val judge: String = "",
    /** Piston language id (fallback server). */ val piston: String = "",
    /** True when the language uses # for comments. */ val hash: Boolean = false
) {
    PYTHON(
        "Python", "py", "application/octet-stream",
        "print(\"Hello from ProtoAI!\")\n" +
            "for i in range(1, 4):\n" +
            "    print(\"Square of\", i, \"is\", i * i)\n",
        judge = "Python (3", piston = "python", hash = true
    ),
    C(
        "C", "c", "application/octet-stream",
        "#include <stdio.h>\n\n" +
            "int main(void) {\n" +
            "    printf(\"Hello from ProtoAI!\\n\");\n" +
            "    for (int i = 1; i <= 3; i++) {\n" +
            "        printf(\"Square of %d is %d\\n\", i, i * i);\n" +
            "    }\n" +
            "    return 0;\n" +
            "}\n",
        judge = "C (GCC", piston = "c"
    ),
    CPP(
        "C++", "cpp", "application/octet-stream",
        "#include <iostream>\n\nint main() {\n    for (int i = 1; i <= 3; i++) {\n        std::cout << \"Square of \" << i << \" is \" << i * i << std::endl;\n    }\n    return 0;\n}\n",
        judge = "C++ (GCC", piston = "c++"
    ),
    JAVA(
        "Java", "java", "application/octet-stream",
        "public class Main {\n    public static void main(String[] args) {\n        for (int i = 1; i <= 3; i++) {\n            System.out.println(\"Square of \" + i + \" is \" + i * i);\n        }\n    }\n}\n",
        judge = "Java (OpenJDK", piston = "java"
    ),
    JS(
        "JavaScript", "js", "application/octet-stream",
        "for (let i = 1; i <= 3; i++) {\n  console.log(`Square of \${i} is \${i * i}`);\n}\n",
        judge = "JavaScript (Node.js", piston = "javascript"
    ),
    GO(
        "Go", "go", "application/octet-stream",
        "package main\n\nimport \"fmt\"\n\nfunc main() {\n\tfor i := 1; i <= 3; i++ {\n\t\tfmt.Println(\"Square of\", i, \"is\", i*i)\n\t}\n}\n",
        judge = "Go (", piston = "go"
    ),
    RUST(
        "Rust", "rs", "application/octet-stream",
        "fn main() {\n    for i in 1..=3 {\n        println!(\"Square of {} is {}\", i, i * i);\n    }\n}\n",
        judge = "Rust (", piston = "rust"
    ),
    KOTLIN(
        "Kotlin", "kt", "application/octet-stream",
        "fun main() {\n    for (i in 1..3) {\n        println(\"Square of \$i is \${i * i}\")\n    }\n}\n",
        judge = "Kotlin (", piston = "kotlin"
    ),
    CSHARP(
        "C#", "cs", "application/octet-stream",
        "using System;\n\nclass Program {\n    static void Main() {\n        for (int i = 1; i <= 3; i++) {\n            Console.WriteLine(\"Square of \" + i + \" is \" + i * i);\n        }\n    }\n}\n",
        judge = "C# (Mono", piston = "csharp"
    ),
    PHP(
        "PHP", "php", "application/octet-stream",
        "<?php\nfor (\$i = 1; \$i <= 3; \$i++) {\n    echo \"Square of \$i is \" . (\$i * \$i) . \"\\n\";\n}\n",
        judge = "PHP (", piston = "php"
    ),
    RUBY(
        "Ruby", "rb", "application/octet-stream",
        "(1..3).each do |i|\n  puts \"Square of #{i} is #{i * i}\"\nend\n",
        judge = "Ruby (", piston = "ruby", hash = true
    ),
    BASH(
        "Bash", "sh", "application/octet-stream",
        "for i in 1 2 3; do\n  echo \"Square of \$i is \$((i * i))\"\ndone\n",
        judge = "Bash (", piston = "bash", hash = true
    ),
    HTML(
        "HTML", "html", "text/html",
        "<!DOCTYPE html>\n<html>\n<head>\n" +
            "  <meta charset=\"utf-8\">\n" +
            "  <meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n" +
            "  <title>Hello</title>\n" +
            "  <style>body{font-family:sans-serif;text-align:center;padding:40px}button{font-size:18px;padding:10px 20px}</style>\n" +
            "</head>\n<body>\n" +
            "  <h1>Hello from ProtoAI</h1>\n" +
            "  <button onclick=\"this.textContent='Clicked!'\">Click me</button>\n" +
            "</body>\n</html>\n"
    )
}
