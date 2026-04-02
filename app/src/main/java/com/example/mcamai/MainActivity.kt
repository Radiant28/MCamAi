package com.example.mcamai

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.mcamai.ui.theme.MCamAITheme
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.content
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var cameraExecutor: ExecutorService

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        enableEdgeToEdge()
        setContent {
            MCamAITheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    CameraScreen(cameraExecutor)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}

@Composable
fun CameraScreen(cameraExecutor: ExecutorService) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted -> hasCameraPermission = granted }
    )
    
    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            launcher.launch(Manifest.perssion.CAMERA)
        }
    }

    var solutionText by remember { mutableStateOf("Point the camera at the problem") }
    var isLoading by remember { mutableStateOf(false) }
    var detectedTextInFrame by remember { mutableStateOf("") }
    var isAutoSolveEnabled by remember { mutableStateOf(true) }
    
    val imageCapture = remember { ImageCapture.Builder().build() }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    // Gemini Model setup (Using stable 1.5-flash)
    val generativeModel = remember {
        GenerativeModel(
            modelName = "gemini-2.5-flash",
            apiKey = "AIzaSyBcS36n94g9ayt0R0kriyvFvmEWxosBGfw" 
        )
    }

    // Logic: Trigger solve when text is detected and stable
    LaunchedEffect(detectedTextInFrame.isNotEmpty(), isAutoSolveEnabled) {
        if (isAutoSolveEnabled && detectedTextInFrame.length >= 3 && !isLoading) {
            Log.d("MCamAI", "Stability timer started for: $detectedTextInFrame")
            delay(1500) // Wait for 1.5 seconds of seeing *any* text
            if (isAutoSolveEnabled && !isLoading) {
                Log.d("MCamAI", "Auto-triggering Gemini request")
                isLoading = true
                takeAction(imageCapture, cameraExecutor, generativeModel) { result ->
                    solutionText = result
                    isLoading = false
                    isAutoSolveEnabled = false // Disable auto to prevent loops
                }
            }
        }
    }

    if (hasCameraPermission) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Half: Camera Preview
            Box(modifier = Modifier.weight(1f)) {
                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx)
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            
                            val imageAnalysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                                .also {
                                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                                        processImageProxy(textRecognizer, imageProxy) { text ->
                                            detectedTextInFrame = text
                                        }
                                    }
                                }

                            try {
                                cameraProvider.unbindAll()
                                cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    CameraSelector.DEFAULT_BACK_CAMERA,
                                    preview,
                                    imageCapture,
                                    imageAnalysis
                                )
                            } catch (e: Exception) {
                                Log.e("MCamAI", "Camera binding failed", e)
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    },
                    modifier = Modifier.fillMaxSize()
                )
                
                // Overlay scanning frame
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val boxWidth = size.width * 0.8f
                    val boxHeight = size.height * 0.3f
                    val left = (size.width - boxWidth) / 2
                    val top = (size.height - boxHeight) / 2
                    
                    drawRect(
                        color = if (detectedTextInFrame.isNotEmpty()) Color.Cyan else Color.Gray,
                        topLeft = Offset(left, top),
                        size = Size(boxWidth, boxHeight),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                // Debug text to see what ML Kit sees
                if (detectedTextInFrame.isNotEmpty()) {
                    Text(
                        text = "Scanning: ${detectedTextInFrame.take(30)}...",
                        color = Color.Cyan,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 40.dp)
                            .background(Color.Black.copy(alpha = 0.5f))
                            .padding(4.dp)
                    )
                }
            }

            // Bottom Half: Result Area
            Column(
                modifier = Modifier
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            isLoading = true
                            takeAction(imageCapture, cameraExecutor, generativeModel) { result ->
                                solutionText = result
                                isLoading = false
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isLoading) "Solving..." else "Solve Now")
                    }
                    
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Switch(
                            checked = isAutoSolveEnabled,
                            onCheckedChange = { isAutoSolveEnabled = it }
                        )
                        Text("AUTO", style = MaterialTheme.typography.labelSmall)
                    }
                }
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Box(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    LatexView(latex = solutionText)
                }
            }
        }
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Camera permission required")
        }
    }
}

@SuppressLint("UnsafeOptInUsageError")
private fun processImageProxy(
    recognizer: com.google.mlkit.vision.text.TextRecognizer,
    imageProxy: ImageProxy,
    onTextFound: (String) -> Unit
) {
    val mediaImage = imageProxy.image
    if (mediaImage != null) {
        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                // Clean the text and update
                val text = visionText.text.trim().replace("\n", " ")
                onTextFound(text)
            }
            .addOnFailureListener { e ->
                Log.e("MCamAI", "ML Kit Error: ${e.message}")
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    } else {
        imageProxy.close()
    }
}

@Composable
fun LatexView(latex: String) {
    val escapedLatex = latex
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\n", " ")

    AndroidView(
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                webViewClient = WebViewClient()
                settings.javaScriptEnabled = true
                setBackgroundColor(0x00000000)
            }
        },
        update = { webView ->
            val html = """
                <html>
                <head>
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <script type="text/x-mathjax-config">
                      MathJax.Hub.Config({
                        tex2jax: {
                          inlineMath: [['$','$'], ['\\(','\\)']],
                          displayMath: [['$$','$$'], ['\\[','\\]']],
                          processEscapes: true
                        }
                      });
                    </script>
                    <script type="text/javascript" async
                        src="https://cdnjs.cloudflare.com/ajax/libs/mathjax/2.7.7/MathJax.js?config=TeX-MML-AM_CHTML">
                    </script>
                    <style>
                        body { color: #1C1B1F; font-family: sans-serif; line-height: 1.6; padding: 10px; }
                        #content { font-size: 16px; }
                    </style>
                </head>
                <body>
                    <div id="content"></div>
                    <script>
                        window.onload = function() {
                            document.getElementById('content').innerHTML = '$escapedLatex';
                            MathJax.Hub.Queue(["Typeset", MathJax.Hub, "content"]);
                        };
                    </script>
                </body>
                </html>
            """.trimIndent()
            webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        },
        modifier = Modifier.fillMaxSize()
    )
}

private fun takeAction(
    imageCapture: ImageCapture,
    executor: ExecutorService,
    model: GenerativeModel,
    onResult: (String) -> Unit
) {
    imageCapture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val bitmap = imageToBitmap(image)
            image.close()

            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                try {
                    val inputContent = content {
                        image(bitmap)
                        text("You are a math and physics expert. Solve the problem in the image. Respond in English. " +
                             "Use LaTeX for ALL formulas. Use single $ for inline formulas and double $$ for block formulas. " +
                             "Important: do not use Markdown formatting like ** for bold text, use plain text and LaTeX.")
                    }
                    val response = model.generateContent(inputContent)
                    withContext(Dispatchers.Main) {
                        onResult(response.text ?: "Recognition error")
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        onResult("Request error: ${e.localizedMessage}")
                    }
                }
            }
        }

        override fun onError(exception: ImageCaptureException) {
            onResult("Camera error: ${exception.message}")
        }
    })
}

private fun imageToBitmap(image: ImageProxy): Bitmap {
    val planeProxy = image.planes[0]
    val buffer = planeProxy.buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    val matrix = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}
