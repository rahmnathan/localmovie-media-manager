const path = require('path');
const BundleAnalyzerPlugin = require('webpack-bundle-analyzer').BundleAnalyzerPlugin;

module.exports = {
    entry: './src/main/js/App.jsx',
    cache: true,
    mode: 'production',
    output: {
        path: path.join(__dirname, 'src/main/resources/static/built'),
        filename: 'bundle.js',
        // Content hash: a new build never reuses a chunk URL, so a cached chunk can't mismatch bundle.js.
        chunkFilename: '[name].[contenthash].bundle.js',
        clean: true,
        publicPath: '/built/'
    },
    module: {
        rules: [
            {
                test: path.join(__dirname, '.'),
                exclude: /(node_modules)/,
                use: [{
                    loader: 'babel-loader',
                    options: {
                        // Babel 8's preset-react compiles JSX for development (jsxDEV) unless told otherwise, and React's
                        // production build has no jsxDEV ("y.jsxDEV is not a function" in 7.196). Keep this explicit.
                        presets: ["@babel/preset-env", ["@babel/preset-react", { runtime: "automatic", development: false }]]
                    }
                }]
            }
        ]
    },
    plugins: process.env.ANALYZE ? [
        new BundleAnalyzerPlugin({
            analyzerMode: 'static',
            reportFilename: 'bundle-report.html',
            openAnalyzer: false
        })
    ] : []
};